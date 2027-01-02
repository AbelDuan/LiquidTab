import com.android.build.api.instrumentation.*
import org.objectweb.asm.*
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import com.android.build.api.artifact.SingleArtifact

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val distribution = Properties().apply {
    file("distribution.properties").inputStream().use { load(it) }
}
fun distributionValue(key: String) = distribution.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() }
    ?: error("Missing distribution property: $key")
val channel = providers.gradleProperty("liquidtabChannel").orElse(distributionValue("channel")).get()
val appVersion = providers.gradleProperty("liquidtabVersion").orElse(distributionValue("version")).get()
val appCode = providers.gradleProperty("liquidtabVersionCode").orElse(distributionValue("versionCode")).get().toInt()
val publishedCode = distributionValue("lastPublishedCode").toInt()
require(channel == "beta" || channel == "stable") { "Use beta or stable" }
require(appVersion.matches(Regex("""\d+\.\d+\.\d+"""))) { "Expected a numeric x.y.z version" }
require(appCode in 1..2100000000 && (if (channel == "stable") appCode > publishedCode else appCode >= publishedCode)) {
    "Invalid or reused release versionCode"
}
require(!providers.gradleProperty("liquidtabVersionName").isPresent) {
    "Use liquidtabVersion, liquidtabVersionCode and liquidtabChannel together"
}
// Only an explicit option on this Gradle invocation may omit SystemUI from a release.
val releaseIncludesSystemUi = gradle.startParameter.projectProperties["liquidtabExcludeSystemUiFromRelease"]
    ?.toBooleanStrict() != true
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) file.inputStream().use(::load)
}
val assistantOverride = providers.gradleProperty("liquidtabAssistant").map(String::toBooleanStrict)
val debugAssistant = assistantOverride.orElse(localProperties.getProperty("liquidtab.debugAssistant", "true").toBooleanStrict())
val releaseAssistant = assistantOverride.orElse(true)
val assistantScopes = setOf("android", "com.miui.personalassistant")
val inactiveScopes = (distributionValue("pausedPackages") + "," + distributionValue("retiredPackages")).split(',').toSet()
val sidebarScope = "com.miui.securitycenter"
// Static recommendations are platform independent. The manager requests
// the device-specific subset through libxposed only on a verified HyperOS host.
val hyperOsScopes = distributionValue("hyperOsScopes").split(',').toSet()
check("com.miui.gallery" in hyperOsScopes && hyperOsScopes.intersect(inactiveScopes).isEmpty())
val scopeTemplate = layout.projectDirectory.file("xposed-scope.list")
val scopeTasks = listOf("debug", "release").map { variant ->
    val assistant = if (variant == "debug") debugAssistant else releaseAssistant
    val includeSystemUi = variant == "debug" || releaseIncludesSystemUi
    val output = layout.buildDirectory.dir("generated/liquidtabScope/$variant")
    android.sourceSets.getByName(variant).apply {
        resources.srcDir(output.get().dir("resources").asFile)
        assets.srcDir(output.get().dir("assets").asFile)
    }
    tasks.register("generate${variant.replaceFirstChar(Char::uppercaseChar)}LiquidTabScope") {
        inputs.file(scopeTemplate)
        inputs.property("hyperOsScopes", hyperOsScopes)
        inputs.property("includeSystemUi", includeSystemUi)
        inputs.property("includeAssistant", assistant)
        inputs.property("assistantScopes", assistantScopes)
        inputs.property("inactiveScopes", inactiveScopes)
        outputs.dir(output)
        doLast {
            val source = scopeTemplate.asFile.readLines().map(String::trim).filter(String::isNotEmpty)
            check(source.distinct().size == source.size && source.none(inactiveScopes::contains))
            check(source.containsAll(hyperOsScopes))
            val entries = source.filter { entry ->
                when (entry) {
                    "com.android.systemui", "com.milink.service" -> includeSystemUi
                    in assistantScopes -> assistant.get()
                    else -> true
                }
            }
            check(assistantScopes.all { (it in entries) == assistant.get() })
            check(!assistant.get() || listOf("com.mi.health", "com.miui.home").all(entries::contains))
            check(("com.android.systemui" in entries) == includeSystemUi)
            check(sidebarScope in entries)
            val (conditional, common) = entries.partition { it in hyperOsScopes }
            output.get().file("assets/liquidtab_hyperos_scope").asFile.apply {
                parentFile.mkdirs()
                writeText(conditional.joinToString(separator = "\n", postfix = "\n"))
            }
            val text = common.joinToString(separator = "\n", postfix = "\n")
            for (file in listOf("resources/META-INF/xposed/scope.list", "assets/xposed_scope")) {
                output.get().file(file).asFile.apply { parentFile.mkdirs(); writeText(text) }
            }
        }
    }
}

android {
    namespace = "io.github.offlineglass"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "io.github.offlineglass"
        minSdk = 35
        targetSdk = 37
        versionCode = appCode
        versionName = appVersion + if (channel == "beta") "beta" else ""
        buildConfigField("boolean", "INCLUDE_SYSTEM_UI", "true")
        buildConfigField("boolean", "DEBUG_FUSION_TWO_ROWS", "false")
        buildConfigField("boolean", "INCLUDE_ASSISTANT", releaseAssistant.get().toString())
        buildConfigField("int", "FORK_PATCH", (findProperty("forkPatch") as String? ?: "0"))
        buildConfigField("String", "FORK_BASE", "\"3.0.2\"")

        vectorDrawables.useSupportLibrary = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    kotlin {
        jvmToolchain(21)
    }

    packaging {
        jniLibs.useLegacyPackaging = false
        jniLibs.keepDebugSymbols += "**/libliquidtab_home_*.so"
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "META-INF/versions/**"
        )
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "DEBUG_FUSION_TWO_ROWS",
                (providers.gradleProperty("liquidtabDebugFusionTwoRows").orNull?.toBooleanStrict() ?: true).toString())
            buildConfigField("boolean", "INCLUDE_ASSISTANT", debugAssistant.get().toString())
            applicationIdSuffix = ""
            isMinifyEnabled = false
        }
        release {
            buildConfigField("boolean", "INCLUDE_SYSTEM_UI", releaseIncludesSystemUi.toString())
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
                if (releaseIncludesSystemUi) "proguard-systemui.pro" else "proguard-exclude-systemui.pro",
            )
        }
    }
}

val homeNativeSource = file("src/main/java/io/github/offlineglass/hook/adapters/mi_home/native")
val buildHomeLspNative by tasks.registering(Exec::class) {
    workingDir(rootProject.projectDir)
    // "py" is the Windows launcher; the release build runs on Linux runners.
    val pythonLauncher = if (org.gradle.internal.os.OperatingSystem.current().isWindows) "py" else "python3"
    commandLine(pythonLauncher, File(homeNativeSource, "inprocess/build.py").absolutePath)
    inputs.dir(homeNativeSource)
    outputs.dir(file("src/main/assets/mi_home_inprocess"))
    outputs.dir(file("src/main/jniLibs/arm64-v8a"))
}
tasks.named("preBuild").configure { dependsOn(buildHomeLspNative, scopeTasks) }

// Read-only checks on the existing transform pass, before D8/R8. No runtime
// instrumentation, separate source scan or app/version list to maintain.
abstract class StartupGuardFactory : AsmClassVisitorFactory<InstrumentationParameters.None> {
    private fun dialogCode(name: String) = name.contains(".hook.adapters.dialogs.") ||
        name.contains(".hook.adapters.permissiondialog.")

    override fun isInstrumentable(classData: ClassData): Boolean {
        val name = classData.className
        if (!name.startsWith("io.github.offlineglass.")) return false
        if (dialogCode(name)) return true
        return when (name.substringAfterLast('.')) {
            "ScannerSession", "HookCoordinator", "HookEntry", "ModernHookEntry", "TargetAdapterRegistry",
            "AppCatalog", "TargetSpecRegistry", "GlassInstaller", "TargetHooks",
            "NavigationFinder", "GlassHostLayout", "GlasmioPanel", "StartupScanPolicy" -> true
            else -> name.contains(".hook.adapters.") && classData.interfaces.any {
                it == "io.github.offlineglass.hook.adapters.TargetAdapter" ||
                    it == "io.github.offlineglass.hook.adapters.AppNavigationState" ||
                    it == "android.view.ViewTreeObserver\$OnPreDrawListener"
            }
        }
    }

    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor {
        val type = classContext.currentClassData.className
        return object : ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
            private var measured = false
            private var beforeDraw = false
            private var bounded = false
            private var placed = false
            override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?,
                                     exceptions: Array<out String>?): MethodVisitor? {
                val next = super.visitMethod(access, name, descriptor, signature, exceptions)
                when (name.substringBefore('-').substringBefore('$')) {
                    "<clinit>", "handleLoadPackage", "onModuleLoaded", "forPackage", "forSpec", "forKey",
                    "onConfigurationReady", "installBootstrapHooks", "installHooks",
                    "findNavigation", "beforeNavigationScan", "onHostPreDraw", "onPreDraw",
                    "onHostFrame", "scheduleScans", "scan", "install", "onActivityResumed",
                    "onNavigationView", "find", "installEnabledHooks", "layoutFirstNavigationFrame",
                    "admit", "nextDelay", "onDraw", "dispatchDraw", "prepareMaterial",
                    "updateSharedGlass", "installCaptureLoop", "onActivityPaused", "onActivityStopped",
                    "onWindowVisibilityChanged", "onHostAttached", "onHostDetached" -> Unit
                    else -> if (!dialogCode(type)) return next
                }
                return object : MethodVisitor(Opcodes.ASM9, next) {
                    override fun visitMethodInsn(op: Int, owner: String, method: String, desc: String, itf: Boolean) {
                        val forbidden = when (owner) {
                            "java/lang/Thread" -> method == "sleep" || method == "join"
                            "java/lang/ProcessBuilder" -> method == "start"
                            "java/lang/Runtime" -> method == "exec"
                            "java/lang/Process" -> method == "waitFor"
                            "android/app/ActivityManager" -> method == "getRunningAppProcesses"
                            "android/os/SystemClock" -> method == "sleep"
                            "java/util/concurrent/CountDownLatch" -> method == "await"
                            "java/util/concurrent/Future", "java/util/concurrent/FutureTask" -> method == "get"
                            "kotlinx/coroutines/BuildersKt" -> method.startsWith("runBlocking")
                            "io/github/offlineglass/targets/AppCatalog" -> method == "getTargets" || method == "getUiTargets"
                            "io/github/offlineglass/targets/TargetSpecRegistry" -> method == "getAll"
                            else -> false
                        }
                        check(!forbidden) { "LiquidTab cold start: $type.$name calls $owner.$method. See design/冷启动与首帧接管规范.md" }
                        when (method) {
                            "addOnGlobalLayoutListener" -> measured = true
                            "add" -> if (owner == "androidx/core/view/OneShotPreDrawListener") beforeDraw = true
                            "admit" -> if (owner.endsWith("/StartupScanPolicy")) bounded = true
                            "layoutFirstNavigationFrame" -> placed = true
                        }
                        super.visitMethodInsn(op, owner, method, desc, itf)
                    }
                }
            }

            override fun visitEnd() {
                if (type == "io.github.offlineglass.hook.ScannerSession")
                    check(measured && beforeDraw && bounded) { "Missing first-layout, pre-draw or bounded scan path" }
                if (type == "io.github.offlineglass.hook.GlassInstaller")
                    check(placed) { "Missing first-frame glass placement" }
                super.visitEnd()
            }
        }
    }
}

// Glasmio 0.1.6 has no public face-fill override for Navigation buttons.
// Adapt the regular face color and dark backing before the renderer caches its recipe.
abstract class ManagerSliderFactory : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun isInstrumentable(classData: ClassData) =
        classData.className.startsWith("io.github.neoruaa.glasmio.ui.GlassControlsKt\$GlasmioSlider\$")

    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor) =
        object : ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
            override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?,
                                     exceptions: Array<out String>?): MethodVisitor {
                val next = super.visitMethod(access, name, descriptor, signature, exceptions)
                return object : MethodVisitor(Opcodes.ASM9, next) {
                    override fun visitMethodInsn(op: Int, owner: String, method: String, desc: String, itf: Boolean) {
                        val slider = owner == "io/github/neoruaa/glasmio/glass/HorizontalControlGestureKt" &&
                            method == "awaitHorizontalControlGesture\$default"
                        super.visitMethodInsn(op, if (slider) "io/github/offlineglass/ui/ManagerSliderGestureKt" else owner,
                            method, desc, itf)
                    }
                }
            }
        }
}

abstract class GlasmioFaceFactory : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun isInstrumentable(classData: ClassData) =
        classData.className == "io.github.neoruaa.glasmio.glass.NavigationGlassFilterKt" ||
        classData.className == "io.github.neoruaa.glasmio.glass.GlassDiffusionKt" ||
            classData.className == "io.github.neoruaa.glasmio.glass.NavigationMaterialRecipe\$Companion"

    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor =
        object : ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
            private val target = "io/github/offlineglass/hook/adapters/xhs/XhsGlassFace"
            private val weightsType = "Lio/github/neoruaa/glasmio/glass/GlassDiffusionFillWeights;"
            private val recipe = "Lio/github/neoruaa/glasmio/glass/NavigationMaterialRecipe;"
            private val material = "Lio/github/neoruaa/glasmio/glass/NavigationGlassMaterial;"
            private val color = "Landroidx/compose/ui/graphics/Color;"
            private var count = 0
            override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?,
                                     exceptions: Array<out String>?): MethodVisitor {
                val next = super.visitMethod(access, name, descriptor, signature, exceptions)
                if (name.substringBefore('-') == "nativeNavigationGlassFilter" && !name.endsWith("\$default")) {
                    val glass = "io/github/neoruaa/glasmio/glass"
                    val scope = "$glass/render/BackdropEffectScope"
                    val geometry = "androidx/compose/ui/geometry"
                    check(descriptor == "(L$scope;L$glass/NavigationGlassGeometryProfile;ZFZZ" +
                        "L$geometry/Offset;L$glass/NativeGlassFilterField;FFL$geometry/Size;ZL$glass/NativeGlassCompletion;FF)V")
                    count++
                    // Each Clear/Regular expression joins at the first float store after
                    // its Clear branch. Adjust the two resolved radii before mip selection.
                    return object : MethodVisitor(Opcodes.ASM9, next) {
                        private var pending: String? = null
                        private var resolved = 0
                        override fun visitCode() {
                            super.visitCode()
                            // Both the atlas and the separate mip passes attenuate the
                            // requested radius with the same size-dependent profile.
                            val profile = "L$glass/NavigationGlassGeometryProfile;"
                            super.visitVarInsn(Opcodes.ALOAD, 1)
                            super.visitVarInsn(Opcodes.ILOAD, 5)
                            super.visitVarInsn(Opcodes.FLOAD, 3) // per-surface frost radius in pixels
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, target, "blurProfile", "(${profile}ZF)$profile", false)
                            super.visitVarInsn(Opcodes.ASTORE, 1)
                        }
                        override fun visitMethodInsn(op: Int, owner: String, method: String, desc: String, itf: Boolean) {
                            super.visitMethodInsn(op, owner, method, desc, itf)
                            if (owner != "$glass/GlassDiffusionKt" || desc != "(FF)F") return
                            if (method == "clearGlassDiffusionBlurRadius") pending = "mainRadius"
                            if (method == "clearGlassDiffusionFillRadius") pending = "fillRadius"
                        }
                        override fun visitVarInsn(op: Int, slot: Int) {
                            val radius = pending
                            if (op == Opcodes.FSTORE && radius != null) {
                                check(radius == if (resolved == 0) "mainRadius" else "fillRadius")
                                super.visitVarInsn(Opcodes.ALOAD, 0)
                                super.visitMethodInsn(Opcodes.INVOKEINTERFACE, scope, "getDensity", "()F", true)
                                super.visitVarInsn(Opcodes.ILOAD, 5) // Clear
                                if (radius == "mainRadius") super.visitVarInsn(Opcodes.FLOAD, 3)
                                super.visitMethodInsn(Opcodes.INVOKESTATIC, target, radius,
                                    if (radius == "mainRadius") "(FFZF)F" else "(FFZ)F", false)
                                pending = null
                                resolved++
                            }
                            super.visitVarInsn(op, slot)
                        }
                        override fun visitMaxs(stack: Int, locals: Int) = super.visitMaxs(stack + 3, locals)
                        override fun visitEnd() {
                            check(resolved == 2 && pending == null) { "Review Glasmio blur radius contract" }
                            super.visitEnd()
                        }
                    }
                }
                // Change the two endpoints before the library interpolates light/dark.
                val endpoint = name.substringBefore('-') == "resolve" &&
                    descriptor == "(Z$material$color${color}FF)$recipe"
                val backing = name == "regularGlassDiffusionRollOff" && descriptor == "(FFF)F"
                val weights = name == "regularGlassDiffusionFillWeights" &&
                    descriptor == "(FFF)$weightsType"
                if (!endpoint && !backing && !weights) return next
                count++
                return object : MethodVisitor(Opcodes.ASM9, next) {
                    override fun visitInsn(opcode: Int) {
                        if (weights && opcode == Opcodes.ARETURN)
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, target, "adjustWeights", "($weightsType)$weightsType", false)
                        if (endpoint && opcode == Opcodes.ARETURN) {
                            super.visitVarInsn(Opcodes.ALOAD, 2)
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, target, "adjust", "($recipe$material)$recipe", false)
                        }
                        if (backing && opcode == Opcodes.FRETURN)
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, target, "darkRollOff", "(F)F", false)
                        super.visitInsn(opcode)
                    }
                    override fun visitMaxs(stack: Int, locals: Int) = super.visitMaxs(stack + 1, locals)
                }
            }
            override fun visitEnd() {
                val expected = if (classContext.currentClassData.className.endsWith("GlassDiffusionKt")) 2 else 1
                check(count == expected) { "Review Glasmio navigation material contract" }
                super.visitEnd()
            }
        }
}

// Standalone overlay processes can have a real optical surface in another
// window. Only select the alpha-preserving variants in such a process. Keep
// the original AGSL constants byte-for-byte for ordinary in-app hosts.
abstract class ExternalGlassSceneFactory : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun isInstrumentable(classData: ClassData) = classData.className in setOf(
        "io.github.neoruaa.glasmio.glass.NativeGlassCompletionKt",
        "io.github.neoruaa.glasmio.glass.NativeControlLensKt",
    )
    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor =
        object : ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
            private val control = classContext.currentClassData.className.endsWith(".NativeControlLensKt")
            private val target = "io/github/offlineglass/hook/glasmio/ExternalGlassScene"
            private val glass = "io/github/neoruaa/glasmio/glass"
            private var matches = 0
            override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?,
                                     exceptions: Array<out String>?): MethodVisitor {
                val next = super.visitMethod(access, name, descriptor, signature, exceptions)
                if (control) {
                    // The two cache factories construct the scene producer and lens consumer.
                    // The held-tab face is an invokedynamic concat argument, not an LDC.
                    // Intercept the assembled AGSL once, before caching, without lambda names.
                    if (!descriptor.startsWith("(ZL$glass/NativeGlassMipAtlas;") ||
                        !descriptor.endsWith("L$glass/render/BackdropEffectScopeImpl;)Ljava/lang/String;")) return next
                    return object : MethodVisitor(Opcodes.ASM9, next) {
                        private var sampler = false
                        override fun visitMethodInsn(op: Int, owner: String, method: String, desc: String, itf: Boolean) {
                            if (owner == "$glass/NativeGlassMipAtlas" && method == "getSamplingFunctions" &&
                                desc == "()Ljava/lang/String;") sampler = true
                            super.visitMethodInsn(op, owner, method, desc, itf)
                        }
                        override fun visitInsn(opcode: Int) {
                            if (opcode == Opcodes.ARETURN && sampler) {
                                matches++
                                super.visitMethodInsn(Opcodes.INVOKESTATIC, target, "control",
                                    "(Ljava/lang/String;)Ljava/lang/String;", false)
                            }
                            super.visitInsn(opcode)
                        }
                    }
                }
                return object : MethodVisitor(Opcodes.ASM9, next) {
                    override fun visitLdcInsn(value: Any) {
                        super.visitLdcInsn(value)
                        if (value !is String) return
                        val idle = "faceResult.rgb = mix(faceResult.rgb, nativeIdleColor.rgb, nativeIdleColor.a);"
                        if (idle !in value || "nativeCompletionFaceForAppearance(" !in value) return
                        val variant = value.replace(idle,
                            "faceResult = float4(faceFill.rgb, 1.0) * (faceFill.a * materialOpacity);\n            " + idle)
                        matches++
                        super.visitLdcInsn(variant)
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, target, "program",
                            "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", false)
                    }
                    override fun visitMaxs(stack: Int, locals: Int) = super.visitMaxs(stack + 1, locals)
                }
            }
            override fun visitEnd() {
                check(if (control) matches == 2 else matches > 0) {
                    "Review external glass scene contract in " + classContext.currentClassData.className
                }
                super.visitEnd()
            }
        }
}

// Glasmio 0.1.6 builds all navigation surface programs from one AGSL prefix.
// Keep its output gutter, shape field, tint, highlight and shadow. Replace only
// the angular exterior key/fill with the visible half of the legacy .60dp line.
abstract class GlasmioHairlineFactory : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun isInstrumentable(classData: ClassData) =
        classData.className == "io.github.neoruaa.glasmio.glass.NativeGlassCompletionKt"

    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor =
        object : ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
            private var prefixes = 0
            private var shaderFactories = 0

            override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?,
                                     exceptions: Array<out String>?): MethodVisitor {
                val next = super.visitMethod(access, name, descriptor, signature, exceptions)
                return object : MethodVisitor(Opcodes.ASM9, next) {
                    private fun emitProgram(regular: String, inset: String, angular: String) {
                        super.visitLdcInsn(regular)
                        super.visitLdcInsn(inset)
                        super.visitLdcInsn(angular)
                        super.visitMethodInsn(Opcodes.INVOKESTATIC,
                            "io/github/offlineglass/hook/glasmio/ExternalGlassScene", "hairline",
                            "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", false)
                    }
                    override fun visitMaxs(stack: Int, locals: Int) = super.visitMaxs(stack + 2, locals)
                    // The filtered variant assembles its coverage gate through
                    // invokedynamic. Apply the gate once to the finished program.
                    override fun visitInsn(op: Int) {
                        if (op == Opcodes.ARETURN && name == "nativeGlassCompletionShader" &&
                            descriptor.endsWith(")Ljava/lang/String;")) {
                            shaderFactories++
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,
                                "io/github/offlineglass/hook/glasmio/ExternalGlassScene", "hairlineCoverage",
                                "(Ljava/lang/String;)Ljava/lang/String;", false)
                        }
                        super.visitInsn(op)
                    }
                    override fun visitLdcInsn(value: Any) {
                        if (value !is String || "float nativeGlassStrokeKeyFill(" !in value) {
                            super.visitLdcInsn(value)
                            return
                        }
                        prefixes++
                        // Difference of two AA coverages, both measured from the lens SDF.
                        // Normalize by the uncovered fraction: compositing behind the face
                        // multiplies by it once, including at subpixel and diagonal edges.
                        val band = """
    float aa = max(abs(field.y) + abs(field.z), .0001);
    float coverage = nativeGlassShapeCoverage(field, shapeAlpha);
    float outer = clamp(.5 + (.30 * density - field.x) / aa, 0.0, 1.0) * shapeAlpha;
    float opacity = (threshold > 0.0 ? 78.0 : 70.0) / 255.0;
    return opacity * clamp((outer - coverage) / max(1.0 - coverage, .000001), 0.0, 1.0);
"""
                        // Premultiplied black behind the existing material contributes
                        // alpha only. Never reconstruct RGB from outside the captured view.
                        val compose = """
    return float4(coveredFace.rgb, coveredFace.a + (1.0 - coveredFace.a) * keyFill);
"""
                        fun replaceBody(src: String, function: String, anchor: String, body: String): String {
                            val start = src.indexOf(function)
                            val open = src.indexOf('{', start)
                            val close = src.indexOf("\n}", open)
                            check(start >= 0 && open > start && close > open && anchor in src.substring(open, close)) {
                                "Review Glasmio hairline contract for $function"
                            }
                            return src.replaceRange(open + 1, close + 1, body)
                        }
                        // A host clipped at the lens boundary has no outside pixels.
                        // Normalize by covered area for a black stroke INSIDE the face.
                        val insetBand = """
    float aa = max(abs(field.y) + abs(field.z), .0001);
    float coverage = nativeGlassShapeCoverage(field, shapeAlpha);
    float inner = clamp(.5 - (.30 * density + field.x) / aa, 0.0, 1.0) * shapeAlpha;
    float opacity = (threshold > 0.0 ? 78.0 : 70.0) / 255.0;
    return opacity * clamp((coverage - inner) / max(coverage, .000001), 0.0, 1.0);
"""
                        val insetCompose = """
    return float4(coveredFace.rgb * (1.0 - keyFill), coveredFace.a);
"""
                        fun program(line: String, finish: String) = replaceBody(
                            replaceBody(value, "float nativeGlassStrokeKeyFill(",
                                "nativeHighlightAngular(field.y, threshold)", line),
                            "float4 nativeGlassBackgroundCompletion(", "float extendedAlpha", finish)
                        // Use Glasmio's horizontal normal for width, never for opacity:
                        // keep a continuous .25dp line at the poles and .48dp on the sides.
                        val angularBand = band.replace(".30 * density",
                            "mix(.25, .48, nativeHighlightAngular(abs(field.y), 0.0)) * density")
                        check(angularBand != band)
                        emitProgram(program(band, compose), program(insetBand, insetCompose),
                            program(angularBand, compose))
                    }
                }
            }
            override fun visitEnd() {
                check(prefixes == 1) { "Review Glasmio completion shader prefix" }
                check(shaderFactories > 0) { "Review Glasmio stroke gates" }
                super.visitEnd()
            }
        }
}

abstract class CompactGlasmioAssets : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceAssets: DirectoryProperty
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: DirectoryProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val packer: RegularFileProperty
    @get:OutputDirectory abstract val packedAssets: DirectoryProperty
    @get:javax.inject.Inject abstract val files: org.gradle.api.file.FileSystemOperations
    @get:javax.inject.Inject abstract val runner: org.gradle.process.ExecOperations

    @TaskAction fun pack() {
        val icons = "glasmio/sfcompose"
        files.sync {
            from(sourceAssets)
            into(packedAssets)
            exclude("$icons/**")
            exclude("mi_home_bridge/**") // superseded by mi_home_inprocess
        }
        runner.exec {
            val launcher =
                if (org.gradle.internal.os.OperatingSystem.current().isWindows) listOf("py", "-3")
                else listOf("python3")
            commandLine(launcher + listOf("-X", "utf8", packer.get().asFile,
                sourceAssets.dir(icons).get().asFile, packedAssets.dir(icons).get().asFile,
                sources.get().asFile))
        }
    }
}

androidComponents.onVariants { variant ->
    variant.instrumentation.transformClassesWith(StartupGuardFactory::class.java, InstrumentationScope.PROJECT) {}
    if (variant.buildType == "debug") variant.packaging.dex.useLegacyPackaging.set(true)
    val compact = tasks.register<CompactGlasmioAssets>(
        "compact" + variant.name.replaceFirstChar(Char::uppercaseChar) + "GlasmioAssets"
    ) {
        packer.set(rootProject.layout.projectDirectory.file("tools/compact_glasmio.py"))
        sources.set(layout.projectDirectory.dir("src/main/java"))
    }
    variant.artifacts.use(compact)
        .wiredWithDirectories(CompactGlasmioAssets::sourceAssets, CompactGlasmioAssets::packedAssets)
        .toTransform(SingleArtifact.ASSETS)
    variant.instrumentation.transformClassesWith(GlasmioHairlineFactory::class.java, InstrumentationScope.ALL) {}
    variant.instrumentation.transformClassesWith(ExternalGlassSceneFactory::class.java, InstrumentationScope.ALL) {}
    variant.instrumentation.transformClassesWith(ManagerSliderFactory::class.java, InstrumentationScope.ALL) {}
    variant.instrumentation.transformClassesWith(GlasmioFaceFactory::class.java, InstrumentationScope.ALL) {}
    val enabled = if (variant.buildType == "debug") debugAssistant else releaseAssistant
    if (enabled.get()) {
        val suffix = variant.name.replaceFirstChar(Char::uppercaseChar)
        val apk = variant.artifacts.get(SingleArtifact.APK)
        val verifier = rootProject.file("tools/tests/assistant_widget_apk.py")
        val verify = tasks.register<Exec>("verify${suffix}AssistantWidgetApk") {
            inputs.dir(apk)
            inputs.file(verifier)
            // "py" 是 Windows 启动器；Linux runner 上用 python3（与上面 buildHomeLspNative 一致）。
            val verifierLauncher =
                if (org.gradle.internal.os.OperatingSystem.current().isWindows) listOf("py", "-3")
                else listOf("python3")
            commandLine(verifierLauncher + listOf(verifier.absolutePath, apk.get().asFile.absolutePath))
        }
        tasks.matching { it.name == "assemble$suffix" }.configureEach { dependsOn(verify) }
    }
}

// D8 keeps the entire extended icon catalog in a non-minified APK. Give the
// debug compiler and D8 the same subset, preserving the original vector code.
@CacheableTask
abstract class DebugMaterialIcons : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE)
    abstract val catalog: ConfigurableFileCollection
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE)
    abstract val consumers: ConfigurableFileCollection
    @get:Input abstract val imports: ListProperty<String>
    @get:OutputFile abstract val jar: RegularFileProperty

    @TaskAction fun extract() {
        val classes = imports.get().map { it.replace('.', '/') + "Kt" }.toMutableSet()
        // The library also invokes vector getters from its symbol fallback table.
        val reference = Regex("androidx/compose/material/icons/[a-z/]+/[A-Za-z0-9_]+Kt")
        for (file in consumers) ZipFile(file).use { aar ->
            ZipInputStream(aar.getInputStream(aar.getEntry("classes.jar"))).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    if (entry.name.endsWith(".class")) {
                        reference.findAll(input.readBytes().toString(Charsets.ISO_8859_1))
                            .forEach { classes.add(it.value) }
                    }
                }
            }
        }
        ZipFile(catalog.singleFile).use { aar ->
            ZipInputStream(aar.getInputStream(aar.getEntry("classes.jar"))).use { input ->
                ZipOutputStream(jar.get().asFile.outputStream().buffered()).use { output ->
                    while (true) {
                        val entry = input.nextEntry ?: break
                        val name = entry.name
                        if (entry.isDirectory || (!name.startsWith("META-INF/") &&
                            name.removeSuffix(".class").substringBefore('$') !in classes)) continue
                        output.putNextEntry(ZipEntry(name).apply { time = 0L })
                        input.copyTo(output)
                        output.closeEntry()
                    }
                }
            }
        }
    }
}

val iconCatalog by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
    attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
}
val glasmioVersion = "0.1.6"
val iconConsumers by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
    attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
}
val iconSources = fileTree("src") { include("main/java/**/*.kt", "debug/java/**/*.kt") }
val debugIcons = tasks.register<DebugMaterialIcons>("debugMaterialIcons") {
    catalog.from(iconCatalog)
    consumers.from(iconConsumers)
    imports.set(providers.provider {
        iconSources.files.flatMap { file ->
            file.useLines { lines ->
                lines.map { it.trim() }.filter { it.startsWith("import androidx.compose.material.icons.") }
                    .map { it.removePrefix("import ").substringBefore(" ") }.toList()
            }
        }.distinct().sorted()
    })
    jar.set(layout.buildDirectory.file("generated/debugIcons/material-icons.jar"))
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    // The scaffold already supplies glasmio-ui and the shared Compose runtime.
    implementation("io.github.neoruaa.glasmio:glasmio-preference:$glasmioVersion") { isTransitive = false }
    implementation("io.github.neoruaa.glasmio:glasmio-scaffold:$glasmioVersion") {
        exclude(group = "androidx.navigation3")
        exclude(group = "androidx.compose.material", module = "material-icons-extended")
    }
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.foundation:foundation")
    releaseImplementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.material:material-icons-core")
    iconCatalog("androidx.compose.material:material-icons-extended-android:1.7.8")
    iconConsumers("io.github.neoruaa.glasmio:glasmio-icons:$glasmioVersion")
    debugImplementation(files(debugIcons.flatMap { it.jar }))
    implementation("androidx.compose.material3:material3:1.5.0-alpha24")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    // Canonical smoothed-corner geometry shared by View/Canvas and Compose.
    implementation("androidx.graphics:graphics-shapes:1.1.0")

    // Navigation 3 owns the secondary-page back stack and predictive-back transition.
    implementation("androidx.navigation3:navigation3-runtime:1.1.4")
    implementation("androidx.navigationevent:navigationevent-compose:1.1.2")

    implementation("top.yukonga.miuix.kmp:miuix-ui-android:0.9.3")
    implementation("top.yukonga.miuix.kmp:miuix-icons-android:0.9.3")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:0.9.3")
    implementation("top.yukonga.miuix.kmp:miuix-blur-android:0.9.3")
    implementation("top.yukonga.miuix.kmp:miuix-squircle-android:0.9.3")
    implementation("top.yukonga.miuix.kmp:miuix-navigation3-ui-android:0.9.3")

    compileOnly("io.github.libxposed:api:101.0.1")
    implementation("io.github.libxposed:service:101.0.0")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
}
