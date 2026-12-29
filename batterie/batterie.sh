#!/system/bin/sh
# Maintient la batterie du Mi 8 entre MIN et MAX % via charging_enabled.
# Charge coupee, la prise alimente seule le telephone et le niveau ne bouge plus.
# Isoler la prise (input_suspend) au-dessus de HAUT % est DESACTIVE (101) : essai du 28/12/2026 sur le Mi 8,
# le port USB se declare vide en 10 s et ne revient pas sans rebrancher le cable ; la batterie se vide.
# Publie aussi la presence reelle du cable (sentinelle_secteur) : charge coupee, Android se croit debranche.
# et si le telephone a accepte la derniere commande de charge (sentinelle_charge).
# Usage (root) : sh batterie.sh start | stop | status | run
# A l'arret normal, la charge d'origine est retablie (charging_enabled=1).

MIN=${MIN:-40}
MAX=${MAX:-60}
HAUT=${HAUT:-101}
TEMP_STOP=${TEMP_STOP:-450}      # dixiemes de degre : coupe la charge a 45,0 C
TEMP_REPRISE=${TEMP_REPRISE:-400} # reprise possible a 40,0 C
INTERVALLE=${INTERVALLE:-30}     # secondes entre deux controles
LOG_TOUS=${LOG_TOUS:-10}         # une ligne de journal tous les N controles
PSY=${PSY:-/sys/class/power_supply}
DOSSIER=${DOSSIER:-/data/local/tmp/batterie}
VERROU_ON=${VERROU_ON:-/sys/power/wake_lock}
VERROU_OFF=${VERROU_OFF:-/sys/power/wake_unlock}

CMD_CHARGE=$PSY/battery/charging_enabled
CMD_ISOLE=$PSY/battery/input_suspend
PUBLIER=${PUBLIER:-settings put global sentinelle_secteur}
PUBLIER_CHARGE=${PUBLIER_CHARGE:-settings put global sentinelle_charge}
PIDF=$DOSSIER/pid
JOURNAL=$DOSSIER/journal.csv
NOM_VERROU=batterie_40_60

lire() { cat "$1" 2>/dev/null; }

est_entier() {
  case ${1#-} in ''|*[!0-9]*) return 1 ;; esac
  return 0
}

# Ecrit puis relit : une ecriture acceptee ne prouve pas que la valeur a change.
regler() {
  [ "$(lire $1)" = "$2" ] && return 0
  for essai in 1 2 3; do
    echo "$2" > $1 2>/dev/null
    [ "$(lire $1)" = "$2" ] && return 0
    sleep 1
  done
  return 1
}
regler_charge() { regler $CMD_CHARGE "$1"; }
regler_isole() { [ -e $CMD_ISOLE ] || return 0; regler $CMD_ISOLE "$1"; }

# La prise d'abord : c'est elle qui empeche le telephone de s'eteindre.
retablir() { regler_isole 0; r=$?; regler_charge 1 && return $r; }

noter() {
  if [ "$(stat -c %s $JOURNAL 2>/dev/null || echo 0)" -gt 2000000 ]; then
    mv $JOURNAL $JOURNAL.1
  fi
  [ -f $JOURNAL ] || echo "date,evenement,niveau,temp_dixiemes,charge,etat,courant_batterie_uA,courant_usb_uA,tension_uV,usb" > $JOURNAL
  echo "$(date '+%Y-%m-%d %H:%M:%S'),$1,$(lire $PSY/battery/capacity),$(lire $PSY/battery/temp),$(lire $CMD_CHARGE),$(lire $PSY/battery/status),$(lire $PSY/battery/current_now),$(lire $PSY/usb/input_current_now),$(lire $PSY/battery/voltage_now),$(lire $PSY/usb/present)" >> $JOURNAL
}

pid_actif() {
  p=$(lire $PIDF)
  est_entier "$p" && tr '\0' ' ' < /proc/$p/cmdline 2>/dev/null | grep -q 'batterie.sh run' && echo $p
}

terminer() {
  trap - EXIT HUP INT TERM
  if retablir; then noter arret; else noter ERREUR_retablissement; fi
  echo $NOM_VERROU > $VERROU_OFF 2>/dev/null
  rm -f $PIDF
  exit ${1:-0}
}

surveiller() {
  mkdir -p $DOSSIER
  if [ -n "$(pid_actif)" ]; then echo "deja actif"; exit 1; fi
  if [ ! -w $CMD_CHARGE ]; then echo "commande de charge inaccessible (root ?)"; exit 1; fi
  echo $$ > $PIDF
  # Sort du groupe de processus d'adbd pour survivre a son redemarrage.
  echo $$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null
  trap 'terminer 0' HUP INT TERM
  trap 'terminer 1' EXIT

  voulu=0      # au depart entre MIN et MAX : ne pas charger
  isole=0
  secteur=
  chaud=0
  echecs=0
  tour=0
  dernier=
  dit=
  noter demarrage
  while :; do
    niveau=$(lire $PSY/battery/capacity)
    temp=$(lire $PSY/battery/temp)
    if est_entier "$niveau" && est_entier "$temp"; then
      echecs=0
      if [ $niveau -ge $MAX ]; then voulu=0
      elif [ $niveau -le $MIN ]; then voulu=1
      fi
      if [ $temp -ge $TEMP_STOP ]; then chaud=1
      elif [ $temp -le $TEMP_REPRISE ]; then chaud=0
      fi
      cible=$voulu
      evt=mesure
      if [ $chaud = 1 ]; then cible=0; evt=SURCHAUFFE; fi

      # Le cable est vu par « present » : « online » tombe a 0 quand la prise est isolee.
      cable=$(lire $PSY/usb/present)
      if [ "$cable" != 1 ] || [ $niveau -le $MAX ]; then isole=0
      elif [ $niveau -ge $HAUT ]; then isole=1
      fi
      regler_isole $isole || evt=ERREUR_isolement
      [ $isole = 1 ] && [ $evt = mesure ] && evt=descente
      if [ "$cable" != "$secteur" ] || [ $((tour % LOG_TOUS)) = 0 ]; then
        [ "$cable" = 1 ] && v=1 || v=0
        $PUBLIER $v:$(date +%s) > /dev/null 2>&1
        secteur=$cable
      fi

      # Branche : empeche la veille profonde, sinon la charge depasserait MAX.
      if [ "$cable" = 1 ]; then
        echo $NOM_VERROU > $VERROU_ON 2>/dev/null
      else
        echo $NOM_VERROU > $VERROU_OFF 2>/dev/null
      fi

      obei=1
      regler_charge $cible || { evt=ERREUR_ecriture; obei=0; }
      if [ $obei != "$dit" ] || [ $((tour % LOG_TOUS)) = 0 ]; then
        $PUBLIER_CHARGE $obei:$(date +%s) > /dev/null 2>&1
        dit=$obei
      fi
      if [ "$cible$evt" != "$dernier" ] || [ $((tour % LOG_TOUS)) = 0 ]; then noter $evt; fi
      dernier=$cible$evt
    else
      echecs=$((echecs + 1))
      noter ERREUR_lecture
      # Mesures perdues : on rend la main au controle de charge d'origine.
      [ $echecs -ge 3 ] && terminer 1
    fi
    tour=$((tour + 1))
    sleep $INTERVALLE &
    wait $!
  done
}

case $1 in
  run) surveiller ;;
  start)
    [ -n "$(pid_actif)" ] && { echo "deja actif, PID $(pid_actif)"; exit 0; }
    mkdir -p $DOSSIER
    setsid nohup sh "$0" run < /dev/null > $DOSSIER/sortie.txt 2>&1 &
    sleep 2
    p=$(pid_actif)
    if [ -n "$p" ]; then echo "actif, PID $p"; else echo "ECHEC du demarrage"; cat $DOSSIER/sortie.txt; exit 1; fi ;;
  stop)
    p=$(pid_actif)
    if [ -n "$p" ]; then
      kill $p
      for i in 1 2 3 4 5 6 7 8; do [ -d /proc/$p ] || break; sleep 1; done
      if [ -d /proc/$p ]; then echo "ECHEC : toujours actif"; exit 1; fi
    fi
    if retablir; then echo "arrete, charge d'origine retablie"; else echo "ERREUR : charge non retablie"; exit 1; fi ;;
  status)
    p=$(pid_actif)
    if [ -n "$p" ]; then echo "actif, PID $p"; else echo "INACTIF"; fi
    echo "niveau=$(lire $PSY/battery/capacity)% temp=$(lire $PSY/battery/temp) charge_autorisee=$(lire $CMD_CHARGE) etat=$(lire $PSY/battery/status) cable=$(lire $PSY/usb/present) prise_isolee=$(lire $CMD_ISOLE)"
    tail -n 5 $JOURNAL 2>/dev/null ;;
  *) echo "usage : $0 start|stop|status|run"; exit 2 ;;
esac
