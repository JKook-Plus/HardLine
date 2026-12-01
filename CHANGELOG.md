# Changelog

Notable changes in each release. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/)
and the version numbers follow [Semantic Versioning](https://semver.org/). Until 1.0.0, any release
may change behaviour or settings.

## [Unreleased]

### Fixed

- A recording made after one that was stopped while paused lost its picture timing, or was lost entirely.
- When the storage filled up or was removed, the app kept showing REC and recorded nothing. It now
  stops and says so, or makes room when loop recording is on. A file that cannot be finished is kept
  instead of deleted, and is not uploaded.

## [0.1.0] - 2026-10-09

First release. The README lists what the app does and what it has been tested with.

[0.1.0]: https://github.com/JKook-Plus/HardLine/releases/tag/v0.1.0
