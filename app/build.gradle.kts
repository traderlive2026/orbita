plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

val versao = property("versao") as String
val chave = System.getenv("ORBITA_KEYSTORE")

android {
    namespace = "br.com.orbita.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "br.com.orbita.app"
        minSdk = 28
        targetSdk = 36
        versionName = versao
        versionCode = versao.split(".").map { it.toInt() }.let { (a, b, c) -> a * 10000 + b * 100 + c }
        buildConfigField("String", "REPO", "\"${property("repo")}\"")
    }
    // A TV tem um pacote próprio: mira o Android 10 para usar a permissão comum de arquivos,
    // porque o Fire TV não grava a de "todos os arquivos".
    flavorDimensions += "aparelho"
    productFlavors {
        create("mobile") { dimension = "aparelho"; buildConfigField("boolean", "TV", "false") }
        create("tv") { dimension = "aparelho"; targetSdk = 29; buildConfigField("boolean", "TV", "true") }
    }
    lint { disable += "ExpiredTargetSdkVersion" }
    signingConfigs {
        if (chave != null) create("release") {
            storeFile = file(chave); storePassword = System.getenv("ORBITA_SENHA")
            keyAlias = "orbita"; keyPassword = System.getenv("ORBITA_SENHA")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true; isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "regras.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources.excludes += setOf("kotlin/**", "META-INF/**", "**.kotlin_builtins", "DebugProbesKt.bin") }
    dependenciesInfo { includeInApk = false; includeInBundle = false }
}
// Música e vídeo: abre AVI, MKV, FLV e outros que o player do Android recusa.
dependencies { implementation("androidx.media3:media3-exoplayer:1.10.1"); implementation("androidx.annotation:annotation:1.9.1"); implementation("androidx.annotation:annotation-experimental:1.4.0") }
// As telas são testadas num Android simulado, sem precisar de aparelho.
android { testOptions { unitTests.isIncludeAndroidResources = true } }
dependencies { testImplementation("junit:junit:4.13.2"); testImplementation("org.robolectric:robolectric:4.16") }
dependencies { testImplementation(System.getenv("JSON_JAR")?.let { files(it) } ?: "org.json:json:20240303") }
