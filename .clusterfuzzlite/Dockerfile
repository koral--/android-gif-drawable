FROM gcr.io/oss-fuzz-base/base-builder:v1@sha256:c9e3165c493e0b43fafd90a46597f518b9f3c62834337e2ba77419c4531c553b
# A JDK for jni.h, the fuzz target fakes the JNIEnv
RUN apt-get update && apt-get install -y --no-install-recommends openjdk-17-jdk-headless
COPY . $SRC/android-gif-drawable
WORKDIR $SRC/android-gif-drawable
COPY .clusterfuzzlite/build.sh $SRC/
