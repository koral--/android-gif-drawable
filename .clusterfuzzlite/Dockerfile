FROM gcr.io/oss-fuzz-base/base-builder:v1@sha256:5c8097e05e14db2ed56754ef6e6f14131df453af715070a64478285dacd09948
# A JDK for jni.h, the fuzz target fakes the JNIEnv
RUN apt-get update && apt-get install -y --no-install-recommends openjdk-17-jdk-headless
COPY . $SRC/android-gif-drawable
WORKDIR $SRC/android-gif-drawable
COPY .clusterfuzzlite/build.sh $SRC/
