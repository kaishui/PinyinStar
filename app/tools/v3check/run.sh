#!/bin/zsh
# PinyinStar Android · V3 纯逻辑离线校验脚本（零外部依赖；不改 build.gradle.kts）
#
# 用法：在 PinyinStar/ 目录下执行
#   zsh app/tools/v3check/run.sh           # 跑全部断言（exit 0 = 全部通过）
#   zsh app/tools/v3check/run.sh emit      # 输出口径转储，供与 Web 版 JS 模块逐行 diff
#
# 前置：已跑过 `gradle :app:compileDebugKotlin --offline`（产出 app/build/tmp/kotlin-classes/debug）。
set -e
ROOT="${0:A:h}/../../.."          # → PinyinStar/
cd "$ROOT"

G="$HOME/.gradle/caches/modules-2/files-2.1"
first() { local m=($~1); echo "${m[1]}"; }

KC=$(first "$G/org.jetbrains.kotlin/kotlin-compiler-embeddable/2.0.21/*/kotlin-compiler-embeddable-2.0.21.jar")
KSTD=$(first "$G/org.jetbrains.kotlin/kotlin-stdlib/2.0.21/*/kotlin-stdlib-2.0.21.jar")
COR=$(first "$G/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.9.0/*/kotlinx-coroutines-core-jvm-1.9.0.jar")
TROVE=$(first "$G/org.jetbrains.intellij.deps/trove4j/*/*/trove4j-*.jar")
SCRIPT=$(first "$G/org.jetbrains.kotlin/kotlin-script-runtime/2.0.21/*/kotlin-script-runtime-2.0.21.jar")
REFL=$(first "$G/org.jetbrains.kotlin/kotlin-reflect/2.0.21/*/kotlin-reflect-2.0.21.jar")
ANNO=$(first "$G/org.jetbrains/annotations/*/*/annotations-*.jar")
ANDROID=$(first "$HOME/Library/Android/sdk/platforms/android-35/android.jar")
APPCLASSES="app/build/tmp/kotlin-classes/debug"
OUT="app/build/tools/v3check"
mkdir -p "$OUT"

if [[ ! -d "$APPCLASSES/com/pinyinstar/engine" ]]; then
  echo "缺少 $APPCLASSES，请先执行 :app:compileDebugKotlin --offline" >&2
  exit 2
fi

java -cp "$KC:$KSTD:$COR:$TROVE:$SCRIPT:$REFL:$ANNO" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -nowarn \
  -cp "$APPCLASSES:$ANDROID:$KSTD" \
  -d "$OUT/v3check.jar" app/tools/v3check/V3LogicCheck.kt

java -cp "$OUT/v3check.jar:$APPCLASSES:$KSTD" v3check.V3LogicCheckKt "$@"
