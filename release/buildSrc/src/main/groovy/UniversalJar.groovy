import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.*
import org.gradle.api.provider.*
import org.gradle.api.tasks.*
import org.objectweb.asm.*
import org.objectweb.asm.commons.ClassRemapper
import org.objectweb.asm.commons.Remapper

import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.jar.Manifest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Packages each compiled implementation separately so its game and loader types resolve only when selected. */
abstract class UniversalJar extends DefaultTask {
    @InputFiles @PathSensitive(PathSensitivity.NAME_ONLY)
    abstract ConfigurableFileCollection getReleaseJars()
    @InputDirectory @PathSensitive(PathSensitivity.RELATIVE)
    abstract DirectoryProperty getBootstrap()
    @InputFile @PathSensitive(PathSensitivity.NONE)
    abstract RegularFileProperty getBootstrapNotice()
    @Input abstract MapProperty<String, String> getVariantKeys()
    @OutputFile abstract RegularFileProperty getArchive()

    private static final String MOD_PACKAGE = 'wherewaterfalls/'
    private static final String FABRIC_BOOTSTRAP = 'wherewaterfalls.bundle.FabricBundle'

    @TaskAction
    void pack() {
        Map<String, File> jars = releaseJars.files.collectEntries { [(it.name): it] }
        def variants = variantKeys.get().entrySet().groupBy { it.value.split('/')[0] }
        def targets = variants.collectEntries { loader, entries ->
            [(loader): entries.collect { it.value.split('/')[1] }.sort { release ->
                release.tokenize('.').collect { it.padLeft(3, '0') }.join('.')
            }]
        }
        if (targets.fabric != targets.neoforge) throw new GradleException('Fabric and NeoForge must cover the same releases')
        List<String> versions = targets.fabric
        File output = archive.get().asFile
        output.parentFile.mkdirs()
        Map<String, byte[]> resources = new TreeMap<>()

        File staged = new File(temporaryDir, output.name)
        staged.withOutputStream { stream ->
            new ZipOutputStream(stream).withCloseable { zip ->
                UniversalJar.write(zip, 'META-INF/LICENSE-bootstrap', bootstrapNotice.get().asFile.bytes)
                File classes = bootstrap.get().asFile
                classes.eachFileRecurse { file ->
                    if (file.file) UniversalJar.write(zip, classes.toPath().relativize(file.toPath()).join('/'), file.bytes)
                }

                variantKeys.get().sort().each { name, key ->
                    def (loader, minecraft) = key.split('/')
                    new ZipFile(jars[name]).withCloseable { jar ->
                        if (minecraft == versions.first()) UniversalJar.writeMetadata(zip, jar, loader, versions)
                        String prefix = MOD_PACKAGE + "variant/${loader}/v${minecraft.replace('.', '_')}/"
                        jar.entries().each { entry ->
                            if (entry.directory) return
                            if (entry.name.endsWith('.class')) {
                                UniversalJar.packClass(zip, UniversalJar.read(jar, entry.name), prefix)
                            } else if (entry.name.startsWith('assets/') || entry.name.startsWith('data/')) {
                                byte[] bytes = UniversalJar.read(jar, entry.name)
                                byte[] previous = resources.putIfAbsent(entry.name, bytes)
                                if (previous != null && !Arrays.equals(previous, bytes)) {
                                    throw new GradleException("Conflicting resource ${entry.name} in ${name}")
                                }
                            }
                        }
                    }
                }
                resources.each { name, bytes -> UniversalJar.write(zip, name, bytes) }
            }
        }
        Files.move(staged.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private static void writeMetadata(ZipOutputStream zip, ZipFile jar, String loader, List<String> versions) {
        if (loader == 'fabric') {
            def manifest = new Manifest(new ByteArrayInputStream(UniversalJar.read(jar, 'META-INF/MANIFEST.MF')))
            manifest.mainAttributes.putValue('Implementation-Title', 'Where Water Falls')
            def serialized = new ByteArrayOutputStream()
            manifest.write(serialized)
            UniversalJar.write(zip, 'META-INF/MANIFEST.MF', serialized.toByteArray())

            Map metadata = new JsonSlurper().parse(UniversalJar.read(jar, 'fabric.mod.json')) as Map
            metadata.entrypoints = [main: [FABRIC_BOOTSTRAP], client: [FABRIC_BOOTSTRAP + 'Client'], modmenu: [FABRIC_BOOTSTRAP + 'ModMenu']]
            metadata.depends.minecraft = versions.collect { '=' + it }
            UniversalJar.write(zip, 'fabric.mod.json', (JsonOutput.prettyPrint(JsonOutput.toJson(metadata)) + '\n').getBytes('UTF-8'))
        } else {
            String path = 'META-INF/neoforge.mods.toml'
            String metadata = new String(UniversalJar.read(jar, path), 'UTF-8')
            // NeoForge numbers its builds after the Minecraft version: 21.0 for 1.21, 21.1 for 1.21.1, 26.1 for 26.1.
            List<String> oldest = versions.first().tokenize('.')
            String series = oldest[0] == '1' ? "${oldest[1]}.${oldest[2] ?: '0'}" : versions.first()
            String exactVersion = 'versionRange="[' + versions.first() + ']"'
            if (!metadata.contains(exactVersion)) throw new GradleException("Missing NeoForge Minecraft range in ${jar.name}")
            metadata = metadata.replaceFirst(/versionRange="\[[^"]+,\)"/, "versionRange=\"[${series},)\"")
            metadata = metadata.replace(exactVersion, 'versionRange="' + versions.collect { "[${it}]" }.join(',') + '"')
            UniversalJar.write(zip, path, metadata.getBytes('UTF-8'))
        }
    }

    private static void packClass(ZipOutputStream zip, byte[] bytes, String prefix) {
        ClassReader reader = new ClassReader(bytes)
        if (!reader.className.startsWith(MOD_PACKAGE)) throw new GradleException("Unexpected class ${reader.className}")
        ClassWriter writer = new ClassWriter(0)
        Remapper remapper = new Remapper(Opcodes.ASM9) {
            @Override
            String map(String name) {
                return name.startsWith(MOD_PACKAGE) ? prefix + name.substring(MOD_PACKAGE.length()) : name
            }
        }
        reader.accept(new ClassRemapper(writer, remapper) {
            @Override
            AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                // Only the bootstrap is a discoverable NeoForge entry point.
                return descriptor == 'Lnet/neoforged/fml/common/Mod;' ? null : super.visitAnnotation(descriptor, visible)
            }
        }, 0)
        UniversalJar.write(zip, remapper.map(reader.className) + '.class', writer.toByteArray())
    }

    private static byte[] read(ZipFile jar, String name) {
        ZipEntry entry = jar.getEntry(name)
        if (entry == null) throw new GradleException("Missing ${name} in ${jar.name}")
        return jar.getInputStream(entry).withCloseable { it.bytes }
    }

    private static void write(ZipOutputStream zip, String name, byte[] bytes) {
        ZipEntry entry = new ZipEntry(name)
        entry.time = 0
        zip.putNextEntry(entry)
        zip.write(bytes)
        zip.closeEntry()
    }
}
