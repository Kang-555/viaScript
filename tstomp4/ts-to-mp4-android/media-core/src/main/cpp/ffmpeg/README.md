Run `scripts/build-ffmpeg.sh`. It installs headers and static libraries under one folder per ABI:

```
ffmpeg/
  arm64-v8a/{include,lib}
  armeabi-v7a/{include,lib}
  x86_64/{include,lib}
```

These generated files are intentionally not committed. Release CI builds them from the pinned official source archive.
