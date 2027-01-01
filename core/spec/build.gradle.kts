import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

plugins {
    id("cleanyourtv.jvm")
    id("cleanyourtv.serialization")
}

dependencies {
    api(project(":core:model"))
    api(libs.kotlinx.serialization.json)
    testImplementation(project(":testing:fixtures"))
}

// The upstream launcher repository, pinned by W1 (DECISIONS-W1.md, D-W1-8).
val upstream = rootProject.layout.projectDirectory.dir("third_party/cleanyourtv")
val upstreamCommit = "bd19f08"

// D28: profiles are converted at build time from the pinned upstream examples and shipped as
// data (profiles.json, with the D26 sure sets).
val generatedProfiles = layout.buildDirectory.dir("generated/profiles")
val candidatesOn = providers.gradleProperty("cyt.candidates").map { it.toBoolean() }.getOrElse(false)
val candidateDir = layout.projectDirectory.dir("candidates")
val convertProfiles by tasks.registering(JavaExec::class) {
    description = "Converts upstream examples/*/debloat.txt into profiles.json"
    val meta = layout.projectDirectory.file("src/main/resources/tv/cleanyour/core/spec/profile-meta.json")
    val unconverted = layout.projectDirectory.file("upstream-feedback/unconverted.txt")
    val examples = upstream.dir("examples")
    inputs.dir(examples).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(meta).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(layout.projectDirectory.file("src/main/resources/tv/cleanyour/core/spec/facts.tsv")).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file(unconverted).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("candidates", candidatesOn)
    if (candidatesOn) inputs.dir(candidateDir).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(generatedProfiles)
    classpath(sourceSets.main.map { it.output.classesDirs }, configurations.named("runtimeClasspath"))
    mainClass.set("tv.cleanyour.core.spec.ProfileConverter")
    maxHeapSize = "256m"
    args(examples.asFile.absolutePath, meta.asFile.absolutePath, upstreamCommit, generatedProfiles.get().asFile.absolutePath, unconverted.asFile.absolutePath)
    if (candidatesOn) args(candidateDir.asFile.absolutePath, candidateDir.file("candidate-meta.json").asFile.absolutePath)
}

// Bundles all upstream themes (including wallpaper collections) and ensures every
// wallpaper.jpg is a valid JPEG <= 260 KB so the TV launcher accepts it.
val generatedThemes = layout.buildDirectory.dir("generated/themes")
val bundleThemes by tasks.registering(Sync::class) {
    val srcThemes = upstream.dir("themes")
    val srcRoot = srcThemes.asFile
    val outRoot = generatedThemes.get().asFile.resolve("tv/cleanyour/core/spec/themes")
    inputs.dir(srcThemes).withPathSensitivity(PathSensitivity.RELATIVE)
    from(srcThemes) {
        include("*/config.json", "*/wallpaper.jpg")
        into("tv/cleanyour/core/spec/themes")
    }
    into(generatedThemes)
    doLast {
        fun isSmallJpeg(f: java.io.File): Boolean {
            if (!f.isFile || f.length() == 0L || f.length() > 260_000L) return false
            val head = ByteArray(2)
            val read = f.inputStream().use { it.read(head) }
            return read == 2 && (head[0].toInt() and 0xFF) == 0xFF && (head[1].toInt() and 0xFF) == 0xD8
        }

        fun writeScaledJpeg(src: java.io.File, dst: java.io.File): Boolean {
            val decoded = runCatching { ImageIO.read(src) }.getOrNull() ?: return false
            val maxW = 1280
            val targetW = if (decoded.width > maxW) maxW else decoded.width
            val targetH = ((decoded.height.toLong() * targetW) / decoded.width.coerceAtLeast(1)).toInt().coerceAtLeast(1)
            val rgb = BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB)
            val g = rgb.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.drawImage(decoded, 0, 0, targetW, targetH, null)
            g.dispose()

            val writer = ImageIO.getImageWritersByFormatName("jpeg").asSequence().firstOrNull() ?: return false
            try {
                for (quality in floatArrayOf(0.82f, 0.68f, 0.55f, 0.42f)) {
                    val baos = ByteArrayOutputStream()
                    val ios = ImageIO.createImageOutputStream(baos)
                    writer.output = ios
                    val param = writer.defaultWriteParam.apply {
                        if (canWriteCompressed()) {
                            compressionMode = ImageWriteParam.MODE_EXPLICIT
                            compressionQuality = quality
                        }
                    }
                    writer.write(null, IIOImage(rgb, null, null), param)
                    ios.close()
                    val bytes = baos.toByteArray()
                    if (bytes.size <= 260_000 || quality == 0.42f) {
                        dst.writeBytes(bytes)
                        return true
                    }
                }
            } finally {
                writer.dispose()
            }
            return false
        }

        if (srcRoot.isDirectory) {
            val ids = mutableListOf<String>()
            srcRoot.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name }?.forEach { themeDir ->
                val configFile = themeDir.resolve("config.json")
                if (!configFile.isFile) return@forEach
                val id = themeDir.name
                ids.add(id)

                val outThemeDir = outRoot.resolve(id).apply { mkdirs() }
                val outWall = outThemeDir.resolve("wallpaper.jpg")

                if (outWall.isFile && !isSmallJpeg(outWall)) {
                    val ok = writeScaledJpeg(outWall, outWall)
                    if (!ok) outWall.delete()
                }

                if (!outWall.isFile) {
                    val colDir = themeDir.resolve("wallpapers")
                    if (colDir.isDirectory) {
                        val candidates = colDir.listFiles()
                            ?.filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png") }
                            ?.sortedWith(compareBy<java.io.File> {
                                if (it.extension.lowercase() in setOf("jpg", "jpeg")) 0 else 1
                            }.thenBy { it.name })
                            .orEmpty()
                        for (img in candidates) {
                            if (isSmallJpeg(img)) {
                                img.copyTo(outWall, overwrite = true)
                                break
                            } else if (writeScaledJpeg(img, outWall)) {
                                break
                            }
                        }
                    }
                }
            }
            outRoot.mkdirs()
            outRoot.resolve("index.txt").writeText(ids.joinToString("\n") + "\n")
        }
    }
}

sourceSets.main {
    resources.srcDir(convertProfiles)
    resources.srcDir(bundleThemes)
}
