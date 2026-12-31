plugins {
    id("servercore.library")
}

description = "Pooled, asynchronous JDBC storage with migrations for MariaDB and PostgreSQL."

dependencies {
    api(project(":servercore-common"))
    implementation(libs.hikari)
    implementation(libs.mariadb)
    implementation(libs.postgresql)
}
