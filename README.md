# MessagesApp

A peer-to-peer messaging app for Android, written in Kotlin.

> **This is a hobby project, made just for fun.** It is not meant to be used
> seriously. Messages are **not encrypted** and nothing here has been audited.
> Do not rely on it for anything private or important.

## What it does

- Live text messages between two phones, with a "delivered" receipt.
- Three ways to reach a contact, switching automatically:
  - local Wi-Fi, with automatic discovery of nearby phones;
  - Bluetooth Low Energy, without pairing in the system settings;
  - Internet, through a small relay server (the `relay` module).
- A profile made of a name and a key pair created on the phone. The phone's
  identifier is derived from the public key.
- Adding a contact by scanning a QR code, by pasting an identifier or a link,
  or by typing an IP address.
- Contacts are marked "verified" or "not verified".

## What it does not do

- No encryption: the keys are only used as an identity for now.
- No message history: messages are gone when the app is closed.
- No background service or notifications: the app has to stay open.
- Text only: no pictures, files, groups or voice messages.
- No hosted relay: you have to run the relay yourself.

## Trying it

A debug APK is attached to the
[releases](https://github.com/UsernameAlreadyTakenSHT/MessagesApp/releases).
Install it on two phones, create a profile on each, then scan one phone's QR
code with the other.

## Building

Open the folder in Android Studio, or run:

```
./gradlew assembleDebug
./gradlew test
```
