#!/usr/bin/env sh
#
# Gradle start up script for UNIX.

# Attempt to set app properties from gradle.properties user's home directory.
PRGDIR=`dirname "$0"`

# Resolve system properties
export JAVA_OPTS="-Xmx2g -Xms128m"

CLASSPATH="$PRGDIR/gradle/wrapper/gradle-wrapper.jar"

execute_jar() {
    java $JAVA_OPTS -jar "$PRGDIR/gradle/wrapper/gradle-wrapper.jar" "$@"
}

# Execute JAR directly
execute_jar "$@"