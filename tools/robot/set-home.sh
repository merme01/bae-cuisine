#!/system/bin/sh
# Designates the robot's home app, verifies it took, and (for Bae) installs the anti-lockout net.
# Run as root on the robot.
#
# Usage: sh set-home.sh <target> [fallback-target]
#   <target>          app.toque/.ui.MainActivity  -> Bae opens at boot.
#                     <stock package>[/<activity>] -> the stock app opens at boot. A bare package is
#                                                    fine: set-home-activity finds its home activity.
#                     The stock app is not the same on a Connect and on a Smart; the caller gives it
#                     (tools\restore-robot.ps1 reads the model from the robot), this file never does.
#   [fallback-target] REQUIRED when <target> is Bae: what to hand the home back to if Bae does not
#                     come up. Never guessed here (same rule as restore.sh): the stock app is not the
#                     same package on a Connect and on a Smart.
#
# No package name is hardcoded in this file. Nothing is assumed from a silent command: the home is
# read back and the script fails if it is not what was asked.
#
# Exit 0: done and verified. Exit 2: nothing can be assumed, read the message.

BAE=app.toque
ALIVE=/data/data/$BAE/files/bae-alive
GUARD=/data/adb/service.d/bae-home.sh
# The net is written NEXT to its place, then renamed: written in place (`cat > $GUARD`), a power cut
# right after the switch could leave Bae as the home app above an empty file, a write failing on a full
# /data lost the previous net, and a net rewritten while it runs reads the new text at its old offset.
# Outside service.d, so that Magisk never runs a half-written copy.
GUARD_NEW=/data/adb/bae-home.sh.new
# Line that only a COMPLETE, current net contains (Bae reads it back the same way).
GUARD_MARK=mResumedActivity

T="$1"
F="$2"
if [ -z "$T" ]; then
  echo "set-home.sh: missing the home target. Nothing was changed."
  exit 2
fi
P=${T%%/*}
# `pm path` is judged by its OUTPUT, not its exit code: some Android builds exit 0 for a package that
# is not installed. A false "installed" here would set a home app that does not exist.
if [ -z "$(pm path "$P" 2>/dev/null)" ]; then
  echo "set-home.sh: package '$P' is not installed on this robot. Nothing was changed: a home app that does not exist leaves the robot starting on nothing."
  exit 2
fi
if [ "$P" = "$BAE" ]; then
  if [ -z "$F" ]; then
    echo "set-home.sh: making Bae the home app needs a fallback target (the stock app of THIS robot) as second argument. Nothing was changed."
    exit 2
  fi
  F_PKG=${F%%/*}
  # Same rule, and it matters more here: this is the net's FALLBACK target. A false "installed" would
  # install a net whose fallback cannot be set — a net that rescues nothing.
  if [ -z "$(pm path "$F_PKG" 2>/dev/null)" ]; then
    echo "set-home.sh: the fallback '$F_PKG' is not installed on this robot: it is probably the other model's stock app. Nothing was changed."
    exit 2
  fi
fi

# The net goes in BEFORE the home is written. Writing the home first leaves a window in which Bae is
# the home app with no net: process death in it is handled below, but a power cut is not — nobody
# would be left to revert, and the robot would boot on a Bae that may not come up. Installed first,
# the net is harmless while the home is still the stock app (it would simply hand the home back to
# the app that already has it).
if [ "$P" = "$BAE" ]; then
  # Anti-lockout net. This robot has no Home, Back or Recents button: if Bae is the home app and
  # does not come up (a crash at boot, a bad update, a damaged preference), the screen stays on
  # something the user cannot leave. This boot script, which does not depend on Bae at all, waits
  # for Bae to say it displayed its screen, and hands the home back to the stock app if it does not.
  mkdir -p /data/adb/service.d
  rm -f "$ALIVE"
  rm -f "$GUARD_NEW"
  cat > "$GUARD_NEW" <<EOF
#!/system/bin/sh
# Written by tools/robot/set-home.sh. Delete this file to drop the net (and set the home back first).
FALLBACK='$F'
ALIVE='$ALIVE'
LOG=/data/local/tmp/bae-home.log
rm -f "\$ALIVE"
while [ "\$(getprop sys.boot_completed)" != "1" ]; do sleep 1; done
# ADB over Wi-Fi is the only way back into a robot stuck on a full-screen app: make sure it is up
# before leaving Bae in charge of the screen. ONLY when adbd asks every new computer to be authorized
# on the robot's screen (ro.adb.secure=1):
# otherwise any device of the home network would get a root shell. Not secure: left as it is (the
# net still hands the home back by itself; the cable stays the way in).
if [ "\$(getprop service.adb.tcp.port)" != "5555" ]; then
  if [ "\$(getprop ro.adb.secure)" = "1" ]; then
    setprop service.adb.tcp.port 5555
    stop adbd; start adbd
    echo "\$(date): adb over Wi-Fi re-enabled on 5555" >> "\$LOG"
  else
    echo "\$(date): ro.adb.secure is not 1: adb over Wi-Fi NOT enabled" >> "\$LOG"
  fi
fi
i=0
while [ \$i -lt 24 ]; do
  if [ -f "\$ALIVE" ]; then exit 0; fi
  sleep 5
  i=\$((i+1))
done
# No token after 2 min. That is NOT enough to call Bae broken: the token is written once, from
# onResume, and this script deleted it a few moments before Bae possibly resumed (service.d and the
# home launch are roughly concurrent), so a working Bae can have lost it. Android itself says who is
# on screen: if Bae is the resumed activity, it is alive and nothing is given back. This is the only
# check that tells a slow start-up (first boot after an update, dexopt) from a broken one.
if dumpsys activity activities 2>/dev/null | grep mResumedActivity | grep -q app.toque; then
  echo "\$(date): no token, but Bae is the activity on screen: left as the home app" >> "\$LOG"
  exit 0
fi
echo "\$(date): Bae neither wrote its token nor is on screen after 2 min; home given back to \$FALLBACK" >> "\$LOG"
cmd package set-home-activity "\$FALLBACK"
am start -a android.intent.action.MAIN -c android.intent.category.HOME
EOF
  chmod 755 "$GUARD_NEW"
  # Not just "the file is there": a truncated or empty copy (/data full, cat > interrupted) would
  # report as a net and rescue nothing. Nothing has been changed yet at this point (the net in place,
  # if any, is untouched), so a bad copy simply stops the script.
  if [ ! -x "$GUARD_NEW" ] || ! grep -q "$GUARD_MARK" "$GUARD_NEW"; then
    rm -f "$GUARD_NEW"
    echo "set-home.sh: the anti-lockout script could not be written (or is incomplete). Nothing was changed: Bae was NOT made the home app."
    exit 2
  fi
  # On disk before the rename, the rename (atomic, new inode: a running net keeps reading its own
  # copy) on disk before the home is written.
  sync
  if ! mv -f "$GUARD_NEW" "$GUARD"; then
    rm -f "$GUARD_NEW"
    echo "set-home.sh: the anti-lockout script could not be put in place ($GUARD). Nothing was changed: Bae was NOT made the home app."
    exit 2
  fi
  sync
fi

cmd package set-home-activity "$T" >/dev/null 2>&1

# Read it back. A quiet set-home-activity proves nothing, and the chooser (ResolverActivity) is NOT
# a home app: taken for a success it would promise a boot that stops on a question instead.
R=$(cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null | tail -n 1)
case "$R" in
  "$P"|"$P"/*) ;;
  *)
    # A switch to Bae that reads the STOCK app back leaves the net it had just written as an orphan:
    # at every boot it would turn ADB over Wi-Fi on and hand the home to the app that already has it.
    # It protects nothing there, so it goes. Never on an empty answer or on the chooser: from there
    # the person can still pick Bae, and the net must then be in place.
    if [ "$P" = "$BAE" ]; then
      case "$R" in
        "$F_PKG"|"$F_PKG"/*) rm -f "$GUARD" "$ALIVE" ;;
      esac
    fi
    echo "set-home.sh: the home app is '$R', not '$P'. Nothing can be assumed; the robot was left as it was."
    exit 2
    ;;
esac

if [ "$P" = "$BAE" ]; then
  # The net was written and checked before the home was touched; it is checked AGAIN here, now that
  # Bae really is the home app, because this is the state that must never exist without a net (a
  # concurrent writer, a full /data, anything). GUARD_MARK is a line only a complete script holds,
  # and it is the line that tells a slow Bae from a broken one, so finding it also proves the net is
  # THIS version of the script and not an older one left behind.
  if [ ! -x "$GUARD" ] || ! grep -q "$GUARD_MARK" "$GUARD"; then
    # Without the net we do not leave Bae as the home app: put it back, and READ IT BACK — dropping
    # the read-back rule here, of all places, would leave Bae as the home app with no way out while
    # the caller is told the revert happened.
    cmd package set-home-activity "$F" >/dev/null 2>&1
    R2=$(cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null | tail -n 1)
    case "$R2" in
      "$F_PKG"|"$F_PKG"/*)
        echo "set-home.sh: the anti-lockout script $GUARD is missing or incomplete. Bae was NOT left as the home app (given back to $R2)."
        ;;
      *)
        echo "set-home.sh: the anti-lockout script $GUARD is missing or incomplete, AND the home app could not be given back: it reads '$R2'. The robot may start on Bae with no automatic way out. Set it by hand: cmd package set-home-activity $F"
        ;;
    esac
    exit 2
  fi
  echo "Bae is the home app ($R), with the anti-lockout net (fallback: $F)."
else
  rm -f "$GUARD"
  rm -f "$ALIVE"
  echo "Home app: $R."
fi
exit 0
