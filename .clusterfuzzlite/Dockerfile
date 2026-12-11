FROM gcr.io/oss-fuzz-base/base-builder:v1@sha256:15b76a159feea3dd1e05f0b9e6ebdd3417728f0649646af68dc3bbb719388df1
# A JDK for jni.h, the fuzz target fakes the JNIEnv
RUN apt-get update && apt-get install -y --no-install-recommends openjdk-17-jdk-headless
COPY . $SRC/android-gif-drawable
WORKDIR $SRC/android-gif-drawable
COPY .clusterfuzzlite/build.sh $SRC/
