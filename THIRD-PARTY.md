# Third-party software

ServerCore itself is licensed under the [Apache License 2.0](LICENSE). The jars for Paper, Folia, Velocity and the administration service contain the
libraries below, under their own licenses. The texts are in [licenses](licenses), and inside of each jar.

| Library | License | Text |
|---|---|---|
| [Gson](https://github.com/google/gson), [Error Prone annotations](https://github.com/google/error-prone) | Apache 2.0 | [LICENSE](LICENSE) |
| [HikariCP](https://github.com/brettwooldridge/HikariCP) | Apache 2.0 | [LICENSE](LICENSE) |
| [Apache Commons Pool](https://commons.apache.org/proper/commons-pool/) | Apache 2.0 | [LICENSE](LICENSE), [notice](licenses/commons-pool2-NOTICE.txt) |
| [Jedis](https://github.com/redis/jedis) | MIT | [text](licenses/jedis-MIT.txt) |
| redis-authx-core | MIT, stated in its published metadata | [text of its sister project](licenses/redis-authx-core-MIT.txt) |
| [JSON-java](https://github.com/stleary/JSON-java) | Public domain | [text](licenses/json-java-public-domain.txt) |
| [Checker Framework qualifiers](https://checkerframework.org) | MIT | [text](licenses/checker-qual-MIT.txt) |
| [MariaDB Connector/J](https://github.com/mariadb-corporation/mariadb-connector-j) | LGPL 2.1 or later | [text](licenses/LGPL-2.1.txt) |
| [PostgreSQL JDBC driver](https://jdbc.postgresql.org) | BSD 2-clause | [text](licenses/postgresql-BSD-2-Clause.txt) |
| OnGres SCRAM, StringPrep and SASLprep (inside of the PostgreSQL driver) | BSD 2-clause | [SCRAM](licenses/ongres-scram-BSD-2-Clause.txt), [StringPrep](licenses/ongres-stringprep-BSD-2-Clause.txt) |
| [SLF4J](https://www.slf4j.org) (only the administration service) | MIT | [text](licenses/slf4j-MIT.txt) |

In the plugin jars the packages of these libraries are renamed to `dev.servercore.libs.*`, so that they do not collide with other plugins. Nothing else
is changed.

**MariaDB Connector/J (LGPL):** you may replace it with your own version. Its source is available at the link above. Change the version in
`gradle/libs.versions.toml`, or put your build into a local Maven repository, and run `./gradlew assemble`.

Paper, Folia and Velocity are only used to compile and test. They are not part of the jars.
