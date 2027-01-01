FROM gcr.io/oss-fuzz-base/base-builder:v1@sha256:1adb339640ec21628528c1c83cb714059762cc8e678415aa6b0e8f2129b66501
# A JDK for jni.h, the fuzz target fakes the JNIEnv
RUN apt-get update && apt-get install -y --no-install-recommends openjdk-17-jdk-headless
COPY . $SRC/android-gif-drawable
WORKDIR $SRC/android-gif-drawable
COPY .clusterfuzzlite/build.sh $SRC/
