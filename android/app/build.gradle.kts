plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "cz.bazar.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "cz.bazar.android"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Podepsaný release jen když prostředí dodá keystore (KEYSTORE_PATH atd.) —
    // bez něj vznikne nepodepsaný APK pro lokální testy.
    signingConfigs {
        create("release") {
            val ksPath = System.getenv("KEYSTORE_PATH")
            if (!ksPath.isNullOrBlank()) {
                storeFile = file(ksPath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (!System.getenv("KEYSTORE_PATH").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
        // UI testy (androidTest) běží bez animací — Espresso pak nečeká na přechody obrazovek.
        animationsDisabled = true
    }
}

dependencies {
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    // Explicitní OkHttp 4.x (Retrofit POM by jinak resolved na 3.14.9)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.retrofit2:converter-gson:2.11.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.core:core-ktx:1.13.1")
    // EXIF orientace fotek před kompresí (spolehlivější než frameworková verze).
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    // Mapa: OpenStreetMap dlaždice jako Leaflet na webu, bez API klíče.
    implementation("org.osmdroid:osmdroid-android:6.1.20")

    // Testy: JUnit 4 + assertions (běží na JVM, ne potřebují emulátor).
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.0.21")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")

    // UI testy: Espresso na emulátoru / telefonu (./gradlew connectedDebugAndroidTest).
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}