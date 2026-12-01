# Changelog

Notable changes in each release. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/)
and the version numbers follow [Semantic Versioning](https://semver.org/). Until 1.0.0, any release
may change behaviour or settings.

## [Unreleased]

### Changed

- FTPS, RTMPS and mail with STARTTLS or SSL/TLS now refuse a server whose certificate is not trusted or
  is for another name, and STARTTLS no longer falls back to plain text. For your own FTPS server with a
  self-signed certificate, turn on "Accept any certificate" in the FTP settings. Certificates that were
  installed on the phone by hand do not count as trusted.

### Fixed

- A recording made after one that was stopped while paused lost its picture timing, or was lost entirely.
- When the storage filled up or was removed, the app kept showing REC and recorded nothing. It now
  stops and says so, or makes room when loop recording is on. A file that cannot be finished is kept
  instead of deleted, and is not uploaded.
- Loop recording deleted videos in the chosen folder that HardLine had not made, checked the free
  space of the phone instead of the memory card, and could delete the file it had just finished.
- On Android 8 to 10 the app crashed when location was switched on or off while the position or speed
  was shown or saved in pictures.
- In release builds, changes to sound, overlay, inset and encoder settings stopped taking effect after a
  while, until the app was restarted.
- Changing the video codec during a recording spoiled the rest of the file. It now starts a new file.
- A USB audio device that could not be started was opened and closed without end, which could crash the
  app. It is now tried once, until it is plugged in again or picked by hand.
- Exit with a USB microphone in use opened the microphone again and kept the app running.
- FTPS uploads to servers with TLS 1.3 arrived incomplete and were reported as uploaded. FTPS now
  leaves out TLS 1.3, and a file is only deleted from the phone when the server confirms its size.

## [0.1.0] - 2026-10-09

First release. The README lists what the app does and what it has been tested with.

[0.1.0]: https://github.com/JKook-Plus/HardLine/releases/tag/v0.1.0
