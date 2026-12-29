#!/system/bin/sh
# Teste batterie.sh sur de fausses valeurs : ne touche pas a la vraie batterie.
# Usage : sh test_batterie.sh /chemin/batterie.sh
SCRIPT=$1
T=/data/local/tmp/batterie_test
rm -rf $T
mkdir -p $T/psy/battery $T/psy/usb
export PSY=$T/psy DOSSIER=$T/etat VERROU_ON=$T/on VERROU_OFF=$T/off INTERVALLE=1 PUBLIER="sh $T/publier" PUBLIER_CHARGE="sh $T/publier_charge"
B=$PSY/battery
echo "echo \$1 > $T/secteur" > $T/publier
echo "echo \$1 > $T/charge" > $T/publier_charge
echo 0 > $B/input_suspend; echo 1 > $PSY/usb/present
isole() {
  obtenu=$(cat $B/input_suspend)
  if [ "$obtenu" = "$2" ]; then echo "OK     $1"; else echo "ECHEC  $1 (attendu $2, obtenu $obtenu)"; echecs=$((echecs + 1)); fi
}
secteur() {
  obtenu=$(cut -d: -f1 $T/secteur)
  if [ "$obtenu" = "$2" ]; then echo "OK     $1"; else echo "ECHEC  $1 (attendu $2, obtenu $obtenu)"; echecs=$((echecs + 1)); fi
}
charge() {
  obtenu=$(cut -d: -f1 $T/charge)
  if [ "$obtenu" = "$2" ]; then echo "OK     $1"; else echo "ECHEC  $1 (attendu $2, obtenu $obtenu)"; echecs=$((echecs + 1)); fi
}
echecs=0
export HAUT=63

verifier() {
  sleep 3
  obtenu=$(cat $B/charging_enabled)
  if [ "$obtenu" = "$2" ]; then echo "OK     $1"; else echo "ECHEC  $1 (attendu $2, obtenu $obtenu)"; echecs=$((echecs + 1)); fi
}

echo 99 > $B/capacity; echo 290 > $B/temp; echo 1 > $B/charging_enabled; echo 1 > $PSY/usb/online
sh $SCRIPT start
verifier "99 % : charge coupee" 0; isole "99 % : prise isolee" 1; secteur "99 % : cable vu" 1; charge "99 % : commande acceptee" 1
echo 61 > $B/capacity; verifier "61 % en descente : charge coupee" 0; isole "61 % : prise toujours isolee" 1
echo 0 > $PSY/usb/present; verifier "cable retire : charge coupee" 0; isole "cable retire : prise liberee" 0; secteur "cable retire : signale" 0
echo 1 > $PSY/usb/present; echo 62 > $B/capacity; verifier "62 % : charge coupee" 0; isole "62 % : sous le seuil, prise utilisee" 0; secteur "cable remis : signale" 1
echo 70 > $B/capacity; verifier "70 % : charge coupee" 0; isole "70 % : prise isolee" 1
echo 60 > $B/capacity; verifier "60 % : charge coupee" 0; isole "60 % : prise de nouveau utilisee" 0
echo 80 > $B/capacity; sleep 3
echo 41 > $B/capacity; verifier "41 % en descente : reste coupee" 0; isole "41 % : prise utilisee" 0
echo 40 > $B/capacity; verifier "40 % : charge activee" 1
echo 59 > $B/capacity; verifier "59 % en montee : reste activee" 1
echo 460 > $B/temp;    verifier "46 C : surchauffe, coupee" 0
echo 420 > $B/temp;    verifier "42 C : toujours coupee" 0
echo 390 > $B/temp;    verifier "39 C : charge reprise" 1
echo 60 > $B/capacity; verifier "60 % : charge coupee" 0
echo 1 > $B/charging_enabled; verifier "valeur modifiee par le systeme : corrigee" 0
echo 90 > $B/capacity; sleep 3; isole "90 % : prise isolee" 1
sh $SCRIPT stop;       verifier "arret : charge d'origine retablie" 1; isole "arret : prise retablie" 0

echo 50 > $B/capacity; sh $SCRIPT start; verifier "demarrage a 50 % : pas de charge" 0
echo "" > $B/capacity; sleep 3; verifier "mesure illisible : charge d'origine retablie" 1
case $(sh $SCRIPT status) in INACTIF*) echo "OK     mesure illisible : script arrete" ;; *) echo "ECHEC  script encore actif"; echecs=$((echecs + 1)) ;; esac

sh $SCRIPT stop > /dev/null
unset HAUT
echo 100 > $B/capacity; echo 290 > $B/temp; sh $SCRIPT start; verifier "reglage normal, 100 % : charge coupee" 0; isole "reglage normal, 100 % : prise jamais isolee" 0
sh $SCRIPT stop > /dev/null
# Commande ecrite mais sans effet : /dev/null accepte tout et ne rend rien.
rm $B/charging_enabled; ln -s /dev/null $B/charging_enabled
sh $SCRIPT start > /dev/null; sleep 5; charge "commande sans effet : signalee" 0
sh $SCRIPT stop > /dev/null
rm -rf $T
echo "Echecs : $echecs"
exit $echecs
