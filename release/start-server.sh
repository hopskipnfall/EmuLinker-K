#!/bin/bash

# 1. ESTABLISH CONTEXT
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

# 2. CONFIGURATION
# Update these variables if you upgrade the jar or change memory settings
JAR_FILE="./lib/emulinker-k-1.1.0.jar"
MAIN_CLASS="org.emulinker.kaillera.pico.ServerMainKt"
LOG_FILE="emulinker.log"
SEARCH_TERM="EmuLinker-K version"
JAVA_OPTS="-Xms64m -Xmx256m -XX:+UseSerialGC -XX:+AlwaysPreTouch"
CLASSPATH="./conf:$JAR_FILE"

# Check for foreground and jar flags
FOREGROUND_MODE=false
JAR_OVERRIDE=""

while [[ "$#" -gt 0 ]]; do
    case $1 in
        --foreground)
            FOREGROUND_MODE=true
            ;;
        --jar|-j)
            if [[ -n "$2" && "$2" != -* ]]; then
                JAR_OVERRIDE="$2"
                shift
            else
                echo "❌ Error: --jar requires a file path argument."
                exit 1
            fi
            ;;
        *)
            echo "❌ Error: Unknown parameter: $1"
            echo "   Usage: $0 [--foreground] [--jar <path>]"
            exit 1
            ;;
    esac
    shift
done

if [ -n "$JAR_OVERRIDE" ]; then
    JAR_FILE="$JAR_OVERRIDE"
    CLASSPATH="./conf:$JAR_FILE"
fi

# 3. PRE-FLIGHT CHECKS

# Check if Java is installed
if ! command -v java &> /dev/null; then
    echo "❌ Error: Java is not installed or not found in your PATH."
    echo "   Please install a Java Runtime Environment (JRE) to continue."
    exit 1
fi

# Verify the jar file actually exists
if [ ! -f "$JAR_FILE" ]; then
    echo "❌ Error: Jar file not found at: $JAR_FILE"
    echo "   Please check the path or filename in the script configuration."
    exit 1
fi

# Check for existing instance
if pgrep -f "$MAIN_CLASS" > /dev/null; then
    echo "❌ Aborted: An instance of EmuLinker-K is already running."
    exit 1
fi

# 3.b UPDATE CHECK
if [ -z "$JAR_OVERRIDE" ]; then
    # setup.sh records whether this install was set up with --beta. Without the file, use prod.
    RELEASE_CHANNEL="prod"
    if [ -f "release-channel.txt" ] && [ "$(head -n 1 release-channel.txt | tr -d '[:space:]')" == "beta" ]; then
        RELEASE_CHANNEL="beta"
    fi
    if [ "$RELEASE_CHANNEL" == "beta" ]; then
        echo "🔍 Checking for updates (beta channel)..."
        RELEASE_INFO_URL="https://raw.githubusercontent.com/hopskipnfall/EmuLinker-K/beta/release/beta.txt"
        SETUP_ARGS=" -s -- --beta"
    else
        echo "🔍 Checking for updates..."
        RELEASE_INFO_URL="https://raw.githubusercontent.com/hopskipnfall/EmuLinker-K/prod/release/prod.txt"
        SETUP_ARGS=""
    fi
    RELEASE_TXT=$(curl -fsSL --max-time 3 "$RELEASE_INFO_URL" || true)

    if [ -n "$RELEASE_TXT" ]; then
        LATEST_VERSION=$(echo "$RELEASE_TXT" | grep "^version=" | cut -d'=' -f2)
        RELEASE_NOTES=$(echo "$RELEASE_TXT" | grep "^releaseNotes=" | cut -d'=' -f2)

        # Extract local version from JAR filename
        # Assumes JAR_FILE format: .../emulinker-k-VERSION.jar
        LOCAL_VERSION=$(basename "$JAR_FILE" | sed -E 's/emulinker-k-(.+)\.jar/\1/')

        if [ -n "$LATEST_VERSION" ] && [ -n "$LOCAL_VERSION" ]; then
            if [ "$LATEST_VERSION" != "$LOCAL_VERSION" ]; then
                echo -e "\n⚠️  \033[1;33mUpdate Available!\033[0m"
                echo "   Current: $LOCAL_VERSION"
                echo "   Latest:  $LATEST_VERSION ($RELEASE_CHANNEL)"
                if [ -n "$RELEASE_NOTES" ]; then
                    echo "   Release Notes: $RELEASE_NOTES"
                fi
                echo "   To upgrade, run:"
                echo -e "   \033[1mcurl -fsSL https://raw.githubusercontent.com/hopskipnfall/EmuLinker-K/master/release/setup.sh | bash$SETUP_ARGS\033[0m\n"
                echo "   Starting server with current version in 5 seconds..."
                sleep 5
            else
                echo "✅ Server is up to date ($LOCAL_VERSION)."
            fi
        else
             echo "⚠️  Could not determine versions. Skipping check."
        fi
    else
        echo "⚠️  Could not fetch update info. Skipping check."
    fi
else
    echo "ℹ️  Using custom jar. Skipping update check."
fi

print_startup_logs() {
    echo "   Reading startup logs..."
    echo "-------------------------------------------------------------------------------"
    if [ -f "$LOG_FILE" ]; then
        # Find the line number of the LAST occurrence of the startup message
        START_LINE=$(grep -n "$SEARCH_TERM" "$LOG_FILE" | tail -n 1 | cut -d: -f1)
        if [ -n "$START_LINE" ]; then
            tail -n "+$START_LINE" "$LOG_FILE"
        else
            echo "   (Startup message not found yet. Showing last 10 lines:)"
            tail -n 10 "$LOG_FILE"
        fi
    else
        echo "⚠️  Warning: $LOG_FILE was not found."
    fi
    echo "-------------------------------------------------------------------------------"
}

# 4. START THE SERVER
if [ "$FOREGROUND_MODE" = true ]; then
    echo "🚀 Starting EmuLinker-K (Foreground Mode)..."
    java $JAVA_OPTS -cp "$CLASSPATH" $MAIN_CLASS
    exit $?
fi

echo "🚀 Starting EmuLinker-K..."

# Run Java directly in the background
nohup java $JAVA_OPTS -cp "$CLASSPATH" $MAIN_CLASS > /dev/null 2>&1 &
SERVER_PID=$!

# 5. VERIFY AND INSPECT LOGS
sleep 3

if ! ps -p $SERVER_PID > /dev/null; then
    echo "❌ Error: The server process died immediately after starting."
    print_startup_logs
    echo "   If nothing was found in the logs, try running ./start-server.sh --foreground to see any error output directly."
    exit 1
fi

echo "✅ Server process running (PID: $SERVER_PID)."
print_startup_logs
