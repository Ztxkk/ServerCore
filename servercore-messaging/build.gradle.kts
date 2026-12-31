plugins {
    id("servercore.library")
}

description = "Redis connection, signed message envelopes, Pub/Sub and Streams."

dependencies {
    api(project(":servercore-common"))
    api(libs.jedis)
}
