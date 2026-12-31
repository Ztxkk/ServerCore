// A module that is published as a Maven artifact.
plugins {
    id("servercore.java")
    `java-library`
    `maven-publish`
}

java {
    withJavadocJar()
}

tasks.withType<Javadoc>().configureEach {
    (options as StandardJavadocDocletOptions).apply {
        encoding = "UTF-8"
        addStringOption("Xdoclint:all,-missing", "-quiet")
    }
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            pom {
                name = project.name
                description = provider { project.description }
                url = "https://github.com/Ztxkk/ServerCore"
                developers {
                    developer {
                        id = "Ztxkk"
                        name = "ZTXk"
                    }
                }
                scm {
                    url = "https://github.com/Ztxkk/ServerCore"
                }
                licenses {
                    license {
                        name = "Apache-2.0"
                        url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                    }
                }
            }
        }
    }
}
