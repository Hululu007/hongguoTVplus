plugins { java }

repositories {
    maven("https://maven.aliyun.com/repository/google") {
        content { includeGroupByRegex("com\\.android\\..*") }
    }
    google()
    mavenCentral()
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation("com.android.tools.build:gradle-api:8.11.0")
    implementation("org.ow2.asm:asm:9.8")
    implementation("org.ow2.asm:asm-tree:9.8")
}
