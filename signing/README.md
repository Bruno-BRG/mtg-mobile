# Release signing key

`release.keystore` signs `com.manaforge.app` since 1.0.12 (PKCS12, alias `manaforge`, certificate SHA-256 `89bc5f7f1b92855e3375679d45307d60175458193c09827ae46f9b3e023d86be`).

It is encrypted with a long random password. This repository is public, so the password is never committed: the owner keeps it. A build takes it from `manaforge.release.storePassword` and `manaforge.release.keyPassword` in `~/.gradle/gradle.properties`, with `manaforge.release.keystore` set to the absolute path of this file and `manaforge.release.keyAlias=manaforge`.

Sign every release with this key. With another one, Android refuses to install over the app.
