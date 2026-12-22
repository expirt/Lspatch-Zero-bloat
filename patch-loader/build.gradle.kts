import java.util.Locale

plugins {
    alias(libs.plugins.agp.app)
}

android {
    defaultConfig {
        multiDexEnabled = false
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    sourceSets {
        named("main") {
            jniLibs.srcDir("src/main/jniLibs")
        }
    }

    packaging {
        jniLibs {
            keepDebugSymbols += "**/*.so"
        }
    }
    namespace = "org.lsposed.lspatch.loader"
}

androidComponents.onVariants { variant ->
    val variantCapped = variant.name.replaceFirstChar { it.uppercase() }

    task<Copy>("copyDex$variantCapped") {
        dependsOn("assemble$variantCapped")
        from("$buildDir/intermediates/dex/${variant.name}/mergeDex$variantCapped/classes.dex")
        rename("classes.dex", "loader.dex")
        into("${rootProject.projectDir}/out/assets/${variant.name}/lspatch")
    }

    task<Copy>("copySo$variantCapped") {
        from("src/main/jniLibs")
        into("${rootProject.projectDir}/out/assets/${variant.name}/lspatch/so")
    }

    task<Copy>("copyGgApk$variantCapped") {
        from("src/main/gg_assets/gg.apk")
        into("${rootProject.projectDir}/out/assets/${variant.name}/lspatch")
    }


    task("copy$variantCapped") {
        dependsOn("copySo$variantCapped")
        dependsOn("copyGgApk$variantCapped")
        dependsOn("copyDex$variantCapped")

        doLast {
            println("Dex and so files has been copied to ${rootProject.projectDir}${File.separator}out")
        }
    }
}

dependencies {
    compileOnly("vector:stubs")
    // :legacy exposes de.robv.* and org.matrix.vector.Startup, and api-exports :xposed
    // (org.matrix.vector.impl.*, io.github.libxposed.api.*).
    implementation("vector:legacy")
    implementation("vector:xposed")
    implementation("vector:bridge")
    implementation("vector:daemon-service")
    implementation(projects.share.android)
    implementation(projects.share.java)

    implementation(libs.gson)
}
