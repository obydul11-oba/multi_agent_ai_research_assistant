# Source this file to put the project toolchain on PATH:
#   source scripts/env.sh
# Toolchain lives in the user's home (installed in U00, no sudo needed):
#   JDK 25 (Temurin) -> ~/.local/opt/jdk, Maven -> ~/.local/opt/maven, uv -> ~/.local/bin
export JAVA_HOME="${JAVA_HOME_OVERRIDE:-$HOME/.local/opt/jdk}"
export MAVEN_HOME="$HOME/.local/opt/maven"
case ":$PATH:" in
  *":$JAVA_HOME/bin:"*) ;;
  *) export PATH="$JAVA_HOME/bin:$MAVEN_HOME/bin:$HOME/.local/bin:$PATH" ;;
esac
