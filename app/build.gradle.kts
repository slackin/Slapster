import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import com.android.build.api.instrumentation.InstrumentationScope
import java.util.Properties
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// The release key is kept outside the project. local.properties says where:
// signing.properties=/path/to/signing.properties
// That file has storeFile (relative to itself), storePassword, keyAlias and keyPassword.
val signingFile = rootProject.file("local.properties").takeIf { it.exists() }
    ?.let { file -> Properties().apply { file.inputStream().use(::load) }.getProperty("signing.properties") }
    ?.let(::file)
    ?.takeIf { it.exists() }

android {
    namespace = "io.github.slackin.slapster"
    compileSdk = 37
    // For taking the names of functions out of the FFmpeg decoder.
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "tel.halcyon.slapster"
        minSdk = 26
        targetSdk = 36
        versionCode = 23
        versionName = "1.7.0"
    }

    signingConfigs {
        if (signingFile != null) {
            val signing = Properties().apply { signingFile.inputStream().use(::load) }
            create("release") {
                storeFile = signingFile.resolveSibling(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // Google Play wants large apps to be optimized. It also makes Slapster a lot smaller.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Lets Google Play show readable crash reports for the FFmpeg decoder.
            ndk.debugSymbolLevel = "SYMBOL_TABLE"
            // Without the key, the release build still works but isn't signed.
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
        // For everyday use on a device. It installs over the debug build and keeps
        // its data, but runs much faster, which saves a lot of battery.
        create("daily") {
            initWith(getByName("release"))
            applicationIdSuffix = ".debug"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources.excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        // Tables and texts of encryption methods that file servers don't use.
        resources.excludes += "/org/bouncycastle/pqc/**"
        resources.excludes += "/org/bouncycastle/x509/*.properties"
    }
}

/**
 * Makes Media3 use the numbers from QueueNumbers for the songs in the queue. QueueNumbersTest
 * checks that what this changes still exists.
 */
abstract class QueueNumbersFactory : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun isInstrumentable(classData: ClassData) = classData.className in
        setOf("androidx.media3.session.LegacyConversions", "androidx.media3.session.MediaSessionLegacyStub")

    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor =
        object : ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
            override fun visitMethod(
                access: Int,
                name: String,
                descriptor: String,
                signature: String?,
                exceptions: Array<out String>?,
            ): MethodVisitor? {
                val method = super.visitMethod(access, name, descriptor, signature, exceptions)
                return when (name + descriptor) {
                    "convertToQueueItemId(I)J" -> null.also {
                        method.visitCode()
                        method.visitVarInsn(Opcodes.ILOAD, 0)
                        method.askQueueNumbers("numberAt", "(I)J")
                        method.visitInsn(Opcodes.LRETURN)
                        method.visitMaxs(2, 1)
                        method.visitEnd()
                    }
                    "onSkipToQueueItem(J)V" -> object : MethodVisitor(Opcodes.ASM9, method) {
                        override fun visitCode() {
                            super.visitCode()
                            visitVarInsn(Opcodes.LLOAD, 1)
                            askQueueNumbers("indexOf", "(J)J")
                            visitVarInsn(Opcodes.LSTORE, 1)
                        }
                    }
                    else -> method
                }
            }
        }

    private fun MethodVisitor.askQueueNumbers(name: String, descriptor: String) = visitMethodInsn(
        Opcodes.INVOKESTATIC,
        "io/github/slackin/slapster/player/QueueNumbers",
        name,
        descriptor,
        /* isInterface = */ false,
    )
}

androidComponents.onVariants { variant ->
    variant.instrumentation.transformClassesWith(QueueNumbersFactory::class.java, InstrumentationScope.ALL) {}
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.ui)
    // Made by scripts/build-ffmpeg-decoder.sh.
    implementation(files("libs/media3-decoder-ffmpeg.aar"))
    implementation(libs.smbj)
    implementation(libs.smbj.rpc)
    implementation(libs.jsch)

    testImplementation(libs.json)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
