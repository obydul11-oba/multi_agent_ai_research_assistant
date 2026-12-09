# Source this file to put the project toolchain on PATH:
#   source scripts/env.sh
# Uses the toolchain in the user's home when it is there (JDK 25 in ~/.local/opt/jdk, Maven in ~/.local/opt/maven,
# uv in ~/.local/bin; installed without sudo in U00); otherwise the java, mvn and uv already on PATH.
if [ -n "${JAVA_HOME_OVERRIDE:-}" ]; then
  export JAVA_HOME="$JAVA_HOME_OVERRIDE"
elif [ -d "$HOME/.local/opt/jdk" ]; then
  export JAVA_HOME="$HOME/.local/opt/jdk"
fi
for dir in "${JAVA_HOME:+$JAVA_HOME/bin}" "$HOME/.local/opt/maven/bin" "$HOME/.local/bin"; do
  [ -n "$dir" ] && [ -d "$dir" ] || continue
  case ":$PATH:" in
    *":$dir:"*) ;;
    *) export PATH="$dir:$PATH" ;;
  esac
done
