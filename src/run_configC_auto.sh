#!/bin/zsh
set -u

S1="10.64.140.5:1099"
S2="10.64.139.218:1099"
RUN_TS="$(date '+%Y%m%d_%H%M%S')"
LOG4="configC_4char_clean_${RUN_TS}.txt"
LOG5="configC_5char_clean_${RUN_TS}.txt"

echo "1) Compiling Coordinator.java..."
javac Coordinator.java || { echo "Compile failed. Stopping."; exit 1; }

echo "2) Warm-up & pre-flight check (excluded from logs)..."
WARMUP="$(java Coordinator a7897b68a0645cd54c92fcf496934eb9 2 4 "$S1" "$S2" 2>&1)"
echo "$WARMUP"

if echo "$WARMUP" | grep -qE "\[SKIP\]|Error:|ERROR"; then
  echo "ABORTING: Check that SearchServer is running on BOTH iMacs ($S1 and $S2)."
  exit 1
fi

if ! echo "$WARMUP" | grep -q "disabled"; then
  echo "WARNING: Coordinator is still using a search timeout. Press Ctrl+C if you meant to disable it."
  sleep 5
fi

run_batch() {
  local LEN="$1"
  local HASH="$2"
  local LOGFILE="$3"
  echo ""
  echo ">>> Starting len=$LEN (saving to $LOGFILE) <<<"
  for T in 1 2 3 4 5 6 8 10; do
    for R in 1 2 3; do
      echo "=== $(date '+%Y-%m-%d %H:%M:%S') | configC | len=$LEN | threads/server=$T | rep=$R ===" | tee -a "$LOGFILE"
      java Coordinator "$HASH" "$LEN" "$T" "$S1" "$S2" 2>&1 | tee -a "$LOGFILE"
    done
  done
  echo ">>> Finished len=$LEN -> $LOGFILE <<<"
}

run_batch 4 "f0a72273c3112e3721b632cb795349ea" "$LOG4"
run_batch 5 "faf4f914b73507f05d676663c3c0cee8" "$LOG5"

echo ""
echo "ALL DONE."
echo "Logs saved: $LOG4 and $LOG5"
