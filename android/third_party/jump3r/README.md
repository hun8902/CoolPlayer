# Jump3r 1.0.5

MP3 encoding uses the Java LAME port by the LAME project and Sciss, LGPL 2.1 or later.
The original sources are included here. See app/src/main/assets/lgpl-2.1.txt.
https://repo.maven.apache.org/maven2/de/sciss/jump3r/1.0.5/

The jar in app/libs contains the unmodified mp3 and mpg packages from the Maven binary.
Desktop entry points and javax.sound wrappers are omitted. To replace the encoder, rebuild
those packages, replace app/libs/jump3r-1.0.5.jar and rebuild the Android project.
