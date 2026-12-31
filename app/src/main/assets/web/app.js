'use strict';
// Vieux telephones dont le navigateur interne n'est plus mis a jour.
if (!Element.prototype.replaceChildren) Element.prototype.replaceChildren = function (...n) { this.textContent = ''; this.append(...n); };
{
  const e = document.createElement('div');
  e.style.cssText = 'display:flex;flex-direction:column;row-gap:1px;position:absolute;visibility:hidden';
  e.append(document.createElement('i'), document.createElement('i'));
  document.body.append(e);
  document.documentElement.classList.toggle('sans-gap', e.scrollHeight !== 1);
  e.remove();
}
const $ = id => document.getElementById(id);
const hex = b => [...new Uint8Array(b)].map(x => x.toString(16).padStart(2, '0')).join('');
const depuisHex = s => Uint8Array.from(s.match(/../g), x => parseInt(x, 16));
/** Ce téléphone regarde sans rien changer. La caméra refuse de toute façon ses commandes : ici, on ne fait que masquer les boutons. */
let consultation = false;
let cle = null, ouvert = false, urlClip = null, listeConnue = '', idLu = '', clips = [], montres = 100;

// Téléphone reconnu : ni la phrase ni la preuve de connexion ne sont gardées, seulement la clé qui ouvre le coffre.
// Sans le jeton révocable du cookie, elle ne sert à rien. Alertes la range dans le coffre d'Android, un navigateur dans sa base.
const coffreAndroid = window.Telechargement && window.Telechargement.garder ? window.Telechargement : null;
// Page ouverte sur le téléphone-caméra lui-même : rien n'y est gardé.
const surCamera = !!(coffreAndroid && coffreAndroid.ici && coffreAndroid.ici());
if (surCamera) { $('souvenir').checked = false; $('souvenir').closest('.choix').hidden = true; }

/** Rubriques : l'adresse porte la rubrique, le bouton retour fonctionne donc normalement. */
const RUBRIQUES = { direct: 'Direct', videos: 'Vidéos', reglages: 'Réglages' };
function montrerRubrique() {
  const r = RUBRIQUES[location.hash.slice(1)] ? location.hash.slice(1) : lireAlerte(location.hash) ? 'videos' : 'direct';
  for (const n of Object.keys(RUBRIQUES)) $('page-' + n).hidden = n !== r;
  for (const a of document.querySelectorAll('nav a')) if (a.hash === '#' + r) a.setAttribute('aria-current', 'page'); else a.removeAttribute('aria-current');
  $('titre').textContent = RUBRIQUES[r];
  if (r !== 'videos') { $('lecteur').pause(); choisirPlusieurs(false); }
  if (r === 'reglages' && ouvert) { montrerAppareils(); montrerJournal(); }
  scrollTo(0, 0);
}
addEventListener('hashchange', montrerRubrique);
// Dans Alertes seulement : retour à la liste des caméras.
if (coffreAndroid && coffreAndroid.accueil) {
  $('versAccueil').hidden = false;
  $('versAccueil').addEventListener('click', e => { e.preventDefault(); coffreAndroid.accueil(); });
}
const icone = nom => {
  const s = document.createElementNS('http://www.w3.org/2000/svg', 'svg'), u = document.createElementNS('http://www.w3.org/2000/svg', 'use');
  s.setAttribute('aria-hidden', 'true'); u.setAttribute('href', '#i-' + nom); s.append(u); return s;
};
const importer = brut => crypto.subtle.importKey('raw', brut, 'AES-GCM', false, ['decrypt']);
function base(mode, action) {
  return new Promise((ok, ko) => {
    const o = indexedDB.open('sentinelle', 1);
    o.onupgradeneeded = () => o.result.createObjectStore('cles');
    o.onerror = () => ko(o.error);
    o.onsuccess = () => {
      const t = o.result.transaction('cles', mode), q = action(t.objectStore('cles'));
      t.oncomplete = () => { o.result.close(); ok(q.result); };
      t.onabort = t.onerror = () => { o.result.close(); ko(t.error); };
    };
  });
}
async function garderCle(brut, aes) {
  if (coffreAndroid) return coffreAndroid.garder(hex(brut));
  await base('readwrite', s => s.put(aes, 'coffre'));
  if (navigator.storage && navigator.storage.persist) navigator.storage.persist().catch(() => {});
  return true;
}
async function lireCle() {
  if (coffreAndroid) { const h = coffreAndroid.cle(); return h ? importer(depuisHex(h)) : null; }
  return await base('readonly', s => s.get('coffre')) || null;
}
async function oublierCle() {
  try { if (coffreAndroid) coffreAndroid.oublier(); else await base('readwrite', s => s.delete('coffre')); } catch { /* rien à oublier */ }
}

async function appel(chemin, corps, entetes, options) {
  const r = await fetch(chemin, corps === undefined ? { headers: entetes || {}, ...options } : { method: 'POST', headers: { 'X-Sentinelle': '1', ...entetes }, body: corps });
  if (r.status === 401 && ouvert) { await oublierCle(); fermer('Ce téléphone n\'est plus reconnu. Saisissez la phrase secrète.'); }
  return r;
}

function fermer(texte) {
  ouvert = false; cle = null; listeConnue = '';
  for (const f of $('vues').children) arreterDirect(f);
  arreterVoix('');
  $('contenu').hidden = true; $('connexion').hidden = false; $('obtenir').hidden = !!window.Telechargement;
  fermerLecteur();
  for (const n of ['grande', 'periode']) if ($(n).open) $(n).close();
  if (lot) lot.arret = true;
  $('lot').hidden = true;
  clips = []; attenteMinis.length = 0; guetteur.disconnect(); oublierMinis();
  $('clips').replaceChildren(); $('vues').replaceChildren();
  $('message').textContent = texte;
  pageVisible();
}

async function ouvrir(aes) {
  const r = await appel('/api/cle');
  if (!r.ok) throw new Error('coffre indisponible');
  const coffre = new Uint8Array(await r.arrayBuffer());
  const privee = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: coffre.slice(0, 12) }, aes, coffre.slice(12));
  cle = await crypto.subtle.importKey('pkcs8', privee, { name: 'RSA-OAEP', hash: 'SHA-256' }, false, ['decrypt']);
  $('phrase').value = '';
  $('message').textContent = '';
  $('connexion').hidden = true; $('contenu').hidden = false; $('obtenir').hidden = true;
  ouvert = true;
  montrerRubrique();
  const a = lireAlerte(location.hash);
  // L'adresse redevient celle de la rubrique : recharger la page ne rouvre pas l'alerte.
  if (a) { history.replaceState(null, '', '#videos'); ouvrirAlerte(a); } else pageVisible();
  boucleEtat(); boucleDirect(); montrerAppareils(); montrerJournal();
}

/** Ouvre la page sans la phrase si ce téléphone est reconnu. Une panne de réseau ne le fait pas oublier. */
async function reprendre() {
  if (!window.crypto || !crypto.subtle) return;
  let aes = null;
  try { aes = await lireCle(); } catch { /* navigation privée */ }
  if (!aes) { pageVisible(); return; }
  $('connexion').hidden = true;
  $('message').textContent = 'Ouverture…';
  for (let essai = 0; essai < 5; essai++) {
    try {
      const r = await appel('/api/reprise', '');
      if (r.status === 401) { await oublierCle(); fermer('Ce téléphone n\'est plus reconnu. Saisissez la phrase secrète.'); return; }
      if (r.ok) { await ouvrir(aes); return; }
    } catch { /* nouvel essai */ }
    await pause(2000);
  }
  fermer('La caméra ne répond pas. Rechargez la page, ou saisissez la phrase secrète.');
}

async function montrerAppareils() {
  const r = await appel('/api/appareils');
  if (!r.ok) return;
  const liste = await r.json(), jour = t => new Date(t).toLocaleDateString('fr-FR');
  $('appareils').replaceChildren(...liste.map(a => {
    const li = document.createElement('li'), t = document.createElement('span');
    const nom = (a.modele ? a.modele + ', ' : '') + (a.application ? 'application Alertes' : 'navigateur');
    t.textContent = a.deconnecte ? 'Application Alertes déconnectée : reçoit encore les alertes' : `${nom} ${a.id.slice(0, 4)}, ajouté le ${jour(a.cree)}, vu le ${jour(a.vu)}` + (a.parrain ? `, invité par ${a.parrain.slice(0, 4)}` : '') + (a.actuel ? ' (ce téléphone)' : '') + (a.consultation && (a.actuel || consultation) ? ', en consultation' : '');
    li.append(t);
    if (!a.actuel && !consultation) {
      if (!a.deconnecte && 'consultation' in a) li.append(choisirDroits(a, nom, liste));
      const b = document.createElement('button');
      b.className = 'lien'; b.textContent = 'Révoquer'; b.setAttribute('aria-label', `Révoquer : ${t.textContent}`);
      b.addEventListener('click', async () => {
        const invites = liste.filter(x => x.parrain === a.id).map(x => x.id.slice(0, 4));
        const reste = invites.length ? ` Attention : ${invites.length > 1 ? 'les téléphones' : 'le téléphone'} ${invites.join(', ')}, qu'il a invité${invites.length > 1 ? 's' : ''}, garde${invites.length > 1 ? 'nt' : ''} leur accès. Révoquez-les aussi si besoin.` : '';
        if (!await demander('Révoquer ce téléphone ?', 'Il perdra l\'accès et ses invitations en attente seront annulées. Pour revenir, il lui faudra un nouveau QR code ou la phrase secrète.' + reste, 'Révoquer', 'danger')) return;
        const q = await appel('/api/revoquer', a.id);
        $('avisAppareils').textContent = q.ok ? 'Téléphone révoqué.' : 'Révocation impossible.';
        await montrerAppareils();
      });
      li.append(b);
    }
    return li;
  }));
  if (!liste.length) { const li = document.createElement('li'); li.textContent = 'Aucun.'; $('appareils').append(li); }
}

/** Droits d'un autre téléphone. */
function choisirDroits(a, nom, liste) {
  const s = document.createElement('select');
  s.setAttribute('aria-label', `Droits de ${nom} ${a.id.slice(0, 4)}`);
  s.append(new Option('Accès complet', 'complet'), new Option('Consultation', 'consultation'));
  s.value = a.consultation ? 'consultation' : 'complet';
  s.addEventListener('change', async () => {
    const q = await appel('/api/droits', `${a.id},${s.value}`), invites = liste.filter(x => x.parrain === a.id && !x.consultation).length;
    $('avisAppareils').textContent = !q.ok ? 'Droits non modifiés.' : s.value === 'complet' ? 'Accès complet accordé.' : 'Ce téléphone est maintenant en consultation.' + (invites ? ' Ceux qu\'il a invités gardent leur accès complet : changez-les aussi si besoin.' : '');
    await montrerAppareils();
  });
  return s;
}

const ACCES = { phrase: 'Phrase secrète correcte', qr: 'Téléphone relié par QR code', reconnu: 'Ouverture par un téléphone reconnu', active: 'Surveillance activée', desactive: 'Surveillance désactivée',
  'phrase-refusee': 'Phrase secrète incorrecte', bloque: 'Essai pendant le blocage', 'qr-refuse': 'QR code expiré ou déjà utilisé', inconnu: 'Téléphone inconnu, retiré, ou session expirée' };
let journal = [], lignesJournal = 10;
// Alertes montre ce journal dans son onglet Historique. Une ancienne version, un navigateur ou le téléphone-caméra le gardent ici.
const journalAilleurs = !!(coffreAndroid && coffreAndroid.journal && coffreAndroid.journal());
$('carteJournal').hidden = journalAilleurs;
$('carteActivite').hidden = !journalAilleurs;
if (journalAilleurs && coffreAndroid.ouvrirJournal) {
  $('ouvrirJournal').hidden = false;
  $('ouvrirJournal').addEventListener('click', () => coffreAndroid.ouvrirJournal());
}
async function montrerJournal() {
  if (journalAilleurs) return;
  const r = await appel('/api/connexions');
  if (!r.ok) return;
  journal = await r.json(); dessinerJournal();
}
function chemin(o) {
  if (o === 'tor') return 'par Tor';
  if (o === 'local') return 'depuis le téléphone-caméra';
  return o.startsWith('vpn-') ? `par VPN, ${o.slice(4)}` : `par le réseau local, ${o}`;
}
function dessinerJournal() {
  const l = journal.filter(x => !$('echecsSeuls').checked || !x.reussi), quand = t => new Date(t).toLocaleString('fr-FR', { dateStyle: 'short', timeStyle: 'short' });
  $('journal').replaceChildren(...l.slice(0, lignesJournal).map(x => {
    const li = document.createElement('li'), t = document.createElement('span'), d = document.createElement('small');
    li.className = x.reussi ? 'reussi' : 'echec';
    t.textContent = (/active$/.test(x.acces) ? '' : x.reussi ? '✓ Réussie : ' : '✕ Refusée : ') + (ACCES[x.acces] || x.acces);
    d.textContent = `${quand(x.fin)}, ${chemin(x.origine)}` + (x.fois > 1 ? ` · ${x.fois} fois depuis ${quand(x.debut)}` : '') + (x.modele ? ` · ${x.modele}` : '') + (x.telephone ? ` · téléphone ${x.telephone.slice(0, 4)}` : '');
    li.append(t, d); return li;
  }));
  if (!l.length) { const li = document.createElement('li'); li.textContent = 'Aucune tentative.'; $('journal').append(li); }
  $('plusJournal').hidden = l.length <= lignesJournal;
}
$('echecsSeuls').addEventListener('change', dessinerJournal);
$('plusJournal').addEventListener('click', () => { lignesJournal += 20; dessinerJournal(); });

$('connexion').addEventListener('submit', async e => {
  e.preventDefault();
  if (!window.crypto || !crypto.subtle) { $('message').textContent = 'Ce navigateur bloque le chiffrement : ouvrez la page en HTTPS.'; return; }
  $('entrer').disabled = true;
  $('message').textContent = 'Vérification…';
  try {
    const p = await (await fetch('/api/parametres')).json();
    const phrase = await crypto.subtle.importKey('raw', new TextEncoder().encode($('phrase').value.normalize('NFC')), 'PBKDF2', false, ['deriveBits']);
    // La phrase reste ici : seule la seconde moitié du résultat est envoyée.
    const bits = await crypto.subtle.deriveBits({ name: 'PBKDF2', hash: 'SHA-256', salt: depuisHex(p.sel), iterations: p.iterations }, phrase, 512);
    const souvenir = $('souvenir').checked;
    const r = await appel('/api/connexion', hex(bits.slice(32)), souvenir ? { 'X-Souvenir': coffreAndroid ? 'application' : 'navigateur' } : {});
    if (r.status === 429) { const a = (await r.json()).attente; $('message').textContent = `Trop d'essais. Réessayez dans ${a} secondes.`; return; }
    if (!r.ok) { $('message').textContent = 'Phrase secrète incorrecte.'; return; }
    const aes = await importer(bits.slice(0, 32));
    await ouvrir(aes);
    let garde = false;
    if (souvenir) try { garde = await garderCle(bits.slice(0, 32), aes); } catch { /* signalé ci-dessous */ }
    if (souvenir && !garde) $('avisAppareils').textContent = 'Ce navigateur n\'a pas pu garder la connexion : la phrase sera redemandée.';
  } catch (err) {
    $('message').textContent = 'Connexion impossible : ' + err.message;
  } finally { $('entrer').disabled = false; }
});

const pause = ms => new Promise(f => setTimeout(f, ms));

const AIDES_VISION = { faible: 'Moins de fausses alertes, mais une personne éloignée ou dans l\'ombre peut être manquée.', normale: 'Équilibre conseillé.', elevee: 'Repère mieux ce qui est petit ou loin, avec plus de fausses alertes.' };
const AIDES_BRUIT = { 'tres-faible': 'Seulement les bruits très forts : choc violent, cri proche.', faible: 'Les bruits forts : porte claquée, cri.', moyenne: 'Les bruits nets : porte, voix forte.', forte: 'Même les bruits légers. Les fausses alertes sont plus fréquentes.' };
const CAUSES = { personne: 'Personne', vehicule: 'Véhicule', autre: 'Autre mouvement', mouvement: 'Mouvement', bruit: 'Bruit', demande: 'À la demande' };
const TYPES = { o: 'voiture', c: 'camion', s: 'bus', t: 'moto', l: 'velo' }, NOMS_TYPES = { voiture: 'Voiture', camion: 'Camion', bus: 'Bus', moto: 'Moto', velo: 'Vélo' };
const LETTRES = { p: 'personne', v: 'vehicule', a: 'autre', m: 'mouvement', b: 'bruit', d: 'demande' };
/** L'identifiant porte la caméra et le déclencheur. Les vidéos d'avant la version 0.10.0 n'ont pas de déclencheur. */
function decrire(id) {
  const m = id.match(/^\d{8}-\d{6}-[0-9a-f]{4}(?:-(arriere|zoom|avant))?(?:-(?:(mouvement|bruit|mixte|demande)|([pvambd]{1,6})([ocstl]{0,5})))?$/) || [];
  return { camera: m[1] || '', causes: m[2] === 'mixte' ? ['mouvement', 'bruit'] : m[2] ? [m[2]] : [...(m[3] || '')].map(x => LETTRES[x]), types: [...(m[4] || '')].map(x => TYPES[x]) };
}
const nomCauses = c => c.length ? c.map((x, n) => n ? CAUSES[x].toLowerCase() : CAUSES[x]).join(' et ') : 'Déclencheur non précisé';
/** Comme les étiquettes : le type remplace « Véhicule » quand il est connu. */
const intitules = c => [].concat(...c.causes.map(x => x === 'vehicule' && c.types.length ? c.types.map(t => NOMS_TYPES[t]) : CAUSES[x]));
const nomCamera = c => NOMS[c] || 'Caméra non précisée';

/** Vidéos à afficher, dans l'ordre. La liste reçue va déjà de la plus récente à la plus ancienne. */
function filtrerClips(liste, { archives, cause, camera, tri }) {
  const l = liste.map(c => ({ ...c, ...decrire(c.id) })).filter(c => (!archives || c.archive) && (!camera || c.camera === camera) &&
    (!cause || (cause === 'inconnue' ? !c.causes.length : c.causes.includes(cause) || c.types.includes(cause))));
  if (tri === 'anciennes') return l.reverse();
  // Tri stable : les plus récentes restent en tête de chaque groupe. Sans indication : à la fin.
  const rang = tri === 'cause' ? c => c.causes.length ? Object.keys(CAUSES).indexOf(c.causes[0]) * 2 + (c.causes.length > 1) : 99
    : tri === 'camera' ? c => ['arriere', 'zoom', 'avant', ''].indexOf(c.camera) : null;
  return rang ? l.sort((a, b) => rang(a) - rang(b)) : l;
}

const NOMS = { arriere: 'Arrière', zoom: 'Arrière, zoom', avant: 'Avant' };

function creerVue(face) {
  const f = document.createElement('figure'), d = document.createElement('div'), i = document.createElement('img'), plan = document.createElement('div'), z = document.createElement('button'), barre = document.createElement('div');
  const l = document.createElement('figcaption'), t = document.createElement('span'), b = document.createElement('button');
  const v = document.createElement('video'), son = document.createElement('button'), info = document.createElement('p');
  f.dataset.face = face;
  d.className = 'cadre'; i.alt = `Image en direct, caméra ${NOMS[face].toLowerCase()}`;
  b.className = 'lien reserve'; b.textContent = 'Tourner';
  b.setAttribute('aria-label', `Tourner l'image, caméra ${NOMS[face].toLowerCase()}`);
  b.addEventListener('click', () => commander('/api/tourner/' + face));
  z.className = 'lien reserve'; z.textContent = 'Zones';
  z.setAttribute('aria-label', `Choisir les zones de détection, caméra ${NOMS[face].toLowerCase()}`);
  z.addEventListener('click', () => modifierZones(f, face));
  const q = document.createElement('button');
  q.className = 'lien reserve'; q.textContent = 'Masquer';
  q.setAttribute('aria-label', `Masquer les maisons voisines, caméra ${NOMS[face].toLowerCase()}`);
  q.addEventListener('click', () => modifierZones(f, face, true));
  plan.className = 'plan'; barre.className = 'actions';
  v.muted = true; v.playsInline = true; v.setAttribute('aria-label', `Vidéo en direct, caméra ${NOMS[face].toLowerCase()}`);
  son.className = 'lien son'; son.textContent = 'Écouter'; son.hidden = true; son.setAttribute('aria-pressed', 'false');
  son.setAttribute('aria-label', `Écouter le son en direct, caméra ${NOMS[face].toLowerCase()}`);
  son.addEventListener('click', () => ecouterDirect(f, son.getAttribute('aria-pressed') !== 'true'));
  info.className = 'liaison'; info.setAttribute('role', 'status'); info.hidden = true;
  const cadrer = document.createElement('button'), verre = document.createElement('div');
  cadrer.className = 'lien reserve'; cadrer.textContent = 'Cadrer';
  cadrer.setAttribute('aria-label', `Choisir la partie filmée, caméra ${NOMS[face].toLowerCase()}`);
  cadrer.addEventListener('click', () => modifierCadrage(f, face));
  const net = document.createElement('button');
  net.className = 'lien reserve'; net.textContent = 'Mise au point';
  net.setAttribute('aria-label', `Régler la mise au point, caméra ${NOMS[face].toLowerCase()}`);
  net.addEventListener('click', () => {
    // Après le changement de rubrique, qui remonte en haut de la page.
    addEventListener('hashchange', () => { $('carteNettete').scrollIntoView({ block: 'start' }); $('nettete-' + face)?.focus({ preventScroll: true }); }, { once: true });
    location.hash = 'reglages';
  });
  verre.className = 'verre'; d.tabIndex = 0; d.setAttribute('role', 'group');
  d.setAttribute('aria-label', `Image de la caméra ${NOMS[face].toLowerCase()}. Touches plus, moins et flèches pour agrandir et déplacer.`);
  plan.append(i, v); verre.append(plan); d.append(verre, info); barre.append(son, b, cadrer, net, z, q);
  loupes.set(f, pincer(d, verre, { double: true })); l.append(t, barre); f.append(d, l); $('vues').append(f);
  return f;
}

const loupes = new WeakMap();

/**
 * Agrandit [cible] dans [boite] : deux doigts, double appui, molette avec Ctrl, touches + − et flèches. Ne change que l'affichage.
 * Position en fractions de la boîte : elle reste juste si la boîte change de taille.
 */
function pincer(boite, cible, { double = false, bouton = true, change = () => {} } = {}) {
  const e = { z: 1, x: 0, y: 0, max: 6, bouge: 0 };
  let doigts = null, souris = null, dernierAppui = null;
  const reduire = document.createElement('button');
  reduire.type = 'button'; reduire.className = 'reduire'; reduire.hidden = true; boite.append(reduire);
  boite.classList.add('pincable'); cible.style.transformOrigin = '0 0';
  const placer = (z, x, y) => {
    const avant = e.z > 1;
    e.z = Math.min(e.max, Math.max(1, z)); if (e.z < 1.02 || e.fige) e.z = 1;
    e.x = Math.min(0, Math.max(1 - e.z, x)); e.y = Math.min(0, Math.max(1 - e.z, y));
    cible.style.transform = e.z === 1 ? '' : `translate(${e.x * 100}%, ${e.y * 100}%) scale(${e.z})`;
    boite.classList.toggle('agrandi', e.z > 1);
    const t = e.z.toFixed(1).replace('.', ',');
    reduire.hidden = !bouton || e.z === 1; reduire.textContent = `×${t} ✕`; reduire.setAttribute('aria-label', `Agrandi ${t} fois, revenir à l'image entière`);
    change(e, avant);
  };
  /** Le point (px, py) de la boîte reste sous le doigt. */
  const autour = (z, px, py) => { const n = Math.min(e.max, Math.max(1, z)), k = n / e.z; placer(n, px - (px - e.x) * k, py - (py - e.y) * k); };
  const point = (cx, cy) => { const r = boite.getBoundingClientRect(); return [(cx - r.left) / r.width, (cy - r.top) / r.height]; };
  const lire = t => {
    const [a, b] = [t[0], t[1] || t[0]];
    return { n: Math.min(2, t.length), p: point((a.clientX + b.clientX) / 2, (a.clientY + b.clientY) / 2), d: Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY) };
  };
  const debut = ev => { if (ev.type === 'touchstart' && ev.touches.length === 1) e.bouge = 0; doigts = ev.touches.length ? lire(ev.touches) : null; };
  boite.addEventListener('touchstart', ev => { if (ev.touches.length > 1 && ev.cancelable) ev.preventDefault(); debut(ev); }, { passive: false });
  boite.addEventListener('touchmove', ev => {
    if (!doigts || (ev.touches.length < 2 && e.z === 1 && !e.libre)) return;
    if (ev.cancelable) ev.preventDefault();
    const n = lire(ev.touches);
    if (n.n === doigts.n) {
      const dx = n.p[0] - doigts.p[0], dy = n.p[1] - doigts.p[1];
      e.bouge += Math.hypot(dx, dy) + (n.n > 1 ? 1 : 0);
      placer(e.z, e.x + dx, e.y + dy);
      if (n.n > 1 && doigts.d > 10) autour(e.z * n.d / doigts.d, n.p[0], n.p[1]);
    }
    doigts = n;
  }, { passive: false });
  for (const n of ['touchend', 'touchcancel']) boite.addEventListener(n, debut);
  boite.addEventListener('wheel', ev => {
    if (!ev.ctrlKey && e.z === 1) return;
    ev.preventDefault(); autour(e.z * Math.exp(-ev.deltaY / 300), ...point(ev.clientX, ev.clientY));
  }, { passive: false });
  boite.addEventListener('mousedown', ev => { e.bouge = 0; if (e.z > 1 && !ev.target.closest('button')) { souris = point(ev.clientX, ev.clientY); ev.preventDefault(); } });
  addEventListener('mousemove', ev => {
    if (!souris) return;
    const p = point(ev.clientX, ev.clientY);
    e.bouge += Math.hypot(p[0] - souris[0], p[1] - souris[1]); placer(e.z, e.x + p[0] - souris[0], e.y + p[1] - souris[1]); souris = p;
  });
  addEventListener('mouseup', () => { souris = null; });
  boite.addEventListener('keydown', ev => {
    if (ev.target !== boite) return;
    const pas = { ArrowLeft: [.1, 0], ArrowRight: [-.1, 0], ArrowUp: [0, .1], ArrowDown: [0, -.1] }[ev.key];
    if (ev.key === '+' || ev.key === '=') autour(e.z * 1.25, .5, .5);
    else if (ev.key === '-') autour(e.z / 1.25, .5, .5);
    else if (pas && e.z > 1) placer(e.z, e.x + pas[0], e.y + pas[1]);
    else return;
    ev.preventDefault();
  });
  if (double) boite.addEventListener('click', ev => {
    if (ev.target.closest('button') || e.bouge > 0.02) { dernierAppui = null; return; }
    if (dernierAppui && ev.timeStamp - dernierAppui.timeStamp < 350 && Math.hypot(ev.clientX - dernierAppui.clientX, ev.clientY - dernierAppui.clientY) < 40) {
      dernierAppui = null; if (e.z > 1) placer(1, 0, 0); else autour(2.5, ...point(ev.clientX, ev.clientY));
    } else dernierAppui = ev;
  });
  reduire.addEventListener('click', ev => { ev.stopPropagation(); placer(1, 0, 0); });
  return Object.assign(e, { autour, point, entier: () => placer(1, 0, 0) });
}

/** Rectangle [x, y, l, h] de l'écran, en fractions, ramené au repère du capteur. */
const versCapteur = ([x, y, l, h], angle) => angle === 90 ? [y, 1 - x - l, h, l] : angle === 180 ? [1 - x - l, 1 - y - h, l, h] : angle === 270 ? [1 - y - h, x, h, l] : [x, y, l, h];

/** Le chemin inverse. */
const versEcran = (r, angle) => versCapteur(r, (360 - angle) % 360);

/**
 * Cadre proportionnel, en fractions de la vue entière à l'écran : coin (x, y) et côté k. La vidéo, plus large que la photo, n'en montre
 * que la part [l, h], centrée : c'est elle qui est dessinée, et que l'on tire par les coins.
 */
const Cadre = {
  borner({ x, y, k }) {
    k = Math.min(1, Math.max(.25, k));
    return { x: Math.min(1 - k, Math.max(0, x)), y: Math.min(1 - k, Math.max(0, y)), k };
  },
  dessin: ({ x, y, k }, [l, h]) => [x + (1 - l) / 2 * k, y + (1 - h) / 2 * k, l * k, h * k],
  /** Le centre reste en place, sauf au bord. */
  zoomer: (c, f) => { const k = Math.min(1, Math.max(.25, c.k * f)); return Cadre.borner({ x: c.x + (c.k - k) / 2, y: c.y + (c.k - k) / 2, k }); },
  /** Le coin [droite, bas] suit le point (px, py), le coin opposé ne bouge pas. */
  tirer(c, part, [droite, bas], px, py) {
    const [gx, gy, gl, gh] = Cadre.dessin(c, part);
    const axe = (debut, taille, p, sens, n) => {
      const ancre = sens ? debut : debut + taille;
      return { ancre, voulu: (sens ? p - ancre : ancre - p) / n, max: (sens ? 1 - ancre : ancre) / ((1 + n) / 2) };
    };
    const a = axe(gx, gl, px, droite, part[0]), b = axe(gy, gh, py, bas, part[1]);
    const k = Math.max(.25, Math.min(a.max, b.max, Math.max(a.voulu, b.voulu)));
    const coin = (ancre, sens, n) => ancre - k * (sens ? (1 - n) / 2 : (1 + n) / 2);
    return Cadre.borner({ x: coin(a.ancre, droite, part[0]), y: coin(b.ancre, bas, part[1]), k });
  },
  lire(texte, angle) { const [x, y, c] = texte.split(',').map(n => n / 1000), r = versEcran([x, y, c, c], angle); return { x: r[0], y: r[1], k: c }; },
  ecrire({ x, y, k }, angle) {
    const [cx, cy] = versCapteur([x, y, k, k], angle), c = Math.round(k * 1000), n = v => Math.min(1000 - c, Math.max(0, Math.round(v * 1000)));
    return `${n(cx)},${n(cy)},${c}`;
  },
};

/** Choix de la partie filmée : un cadre à déplacer et à agrandir, posé sur la vue entière. */
async function modifierCadrage(f, face) {
  if (f.querySelector('.outils')) return;
  const ENTIER = '0,0,1000', actuel = f.dataset.voulu || f.dataset.cadrage, angle = +f.dataset.rotation;
  const legende = f.querySelector('figcaption'), d = f.querySelector('.cadre'), loupe = loupes.get(f);
  const zone = document.createElement('div'), outils = document.createElement('div'), aide = document.createElement('p'), taille = document.createElement('p'), actions = document.createElement('div');
  const AIDE = 'Glissez le cadre avec un doigt. Tirez un coin pour changer sa taille : il garde les proportions de la vidéo. Ce qui est hors cadre ne sera ni filmé ni surveillé. Pendant ce réglage, la caméra filme la vue entière ; les masques restent en place.';
  let part = [1, 1], c = null, geste = null, fini = false;
  const dessiner = () => {
    const [x, y, l, h] = Cadre.dessin(c, part);
    zone.style.left = x * 100 + '%'; zone.style.top = y * 100 + '%'; zone.style.width = l * 100 + '%'; zone.style.height = h * 100 + '%';
    taille.textContent = c.k > .995 ? 'Vue entière' : `Agrandi ×${(1 / c.k).toFixed(1).replace('.', ',')}`;
  };
  const poser = n => { if (c) { c = n; dessiner(); } };
  const finir = () => { fini = true; zone.remove(); outils.remove(); legende.hidden = false; loupe.fige = false; };
  const bouton = (texte, classe, action, nom) => { const b = document.createElement('button'); b.textContent = texte; b.className = classe; if (nom) b.setAttribute('aria-label', nom); b.addEventListener('click', action); actions.append(b); return b; };
  const envoyer = async t => {
    try {
      const r = await appel('/api/cadrage/' + face, t);
      if (r.ok) { finir(); montrerEtat(await r.json()); return; }
    } catch { /* message ci-dessous */ }
    aide.textContent = 'Cadrage non enregistré. Réessayez.';
  };
  const reglage = [
    bouton('Filmer ce cadre', '', () => envoyer(Cadre.ecrire(c, angle))),
    bouton('Plus serré', 'second', () => poser(Cadre.zoomer(c, .8)), 'Réduire le cadre'),
    bouton('Plus large', 'second', () => poser(Cadre.zoomer(c, 1.25)), 'Agrandir le cadre'),
  ];
  if (actuel !== ENTIER) bouton('Vue entière', 'second', () => envoyer(ENTIER));
  bouton('Annuler', 'second', () => { finir(); appel('/api/viser/' + face, '0').then(async r => { if (r.ok) montrerEtat(await r.json()); }).catch(() => {}); });
  const montrer = oui => { zone.hidden = !oui; for (const b of reglage) b.disabled = !oui; };

  zone.className = 'bandes'; zone.tabIndex = 0; zone.setAttribute('role', 'group');
  zone.setAttribute('aria-label', 'Partie filmée. Flèches pour déplacer, plus et moins pour changer la taille.');
  for (const coin of [[0, 0], [1, 0], [0, 1], [1, 1]]) {
    const p = document.createElement('i');
    p.className = 'poignee' + (coin[0] ? ' droite' : '') + (coin[1] ? ' bas' : ''); p.dataset.coin = coin.join(''); zone.append(p);
  }
  const point = e => { const r = d.getBoundingClientRect(); return [(e.clientX - r.left) / r.width, (e.clientY - r.top) / r.height]; };
  zone.addEventListener('pointerdown', e => {
    if (geste || !c) return;
    e.preventDefault(); zone.focus({ preventScroll: true }); zone.setPointerCapture(e.pointerId);
    const p = point(e), [x, y, l, h] = Cadre.dessin(c, part), coin = e.target.dataset.coin && [...e.target.dataset.coin].map(Number);
    // Écart entre le doigt et le coin : le cadre ne saute pas au premier contact.
    geste = { id: e.pointerId, p, depart: c, coin, ecart: coin && [x + coin[0] * l - p[0], y + coin[1] * h - p[1]] };
  });
  zone.addEventListener('pointermove', e => {
    if (!geste || e.pointerId !== geste.id) return;
    const p = point(e), g = geste;
    poser(g.coin ? Cadre.tirer(g.depart, part, g.coin, p[0] + g.ecart[0], p[1] + g.ecart[1])
      : Cadre.borner({ ...g.depart, x: g.depart.x + p[0] - g.p[0], y: g.depart.y + p[1] - g.p[1] }));
  });
  for (const n of ['pointerup', 'pointercancel']) zone.addEventListener(n, e => { if (geste && e.pointerId === geste.id) geste = null; });
  zone.addEventListener('keydown', e => {
    const pas = { ArrowLeft: [-.02, 0], ArrowRight: [.02, 0], ArrowUp: [0, -.02], ArrowDown: [0, .02] }[e.key];
    if (!c) return;
    if (pas) poser(Cadre.borner({ ...c, x: c.x + pas[0], y: c.y + pas[1] }));
    else if (e.key === '+' || e.key === '=') poser(Cadre.zoomer(c, 1.05));
    else if (e.key === '-') poser(Cadre.zoomer(c, .95));
    else return;
    e.preventDefault();
  });

  arreterDirect(f); loupe.entier(); loupe.fige = true; montrer(false);
  aide.className = 'aide'; aide.setAttribute('role', 'status'); aide.textContent = 'La caméra passe à la vue entière…';
  taille.className = 'aide'; actions.className = 'actions'; outils.className = 'outils'; outils.append(aide, taille, actions);
  d.append(zone); legende.hidden = true; f.append(outils);

  // Tant que ce réglage est ouvert, la page redemande la vue entière. Page fermée ou cachée : la caméra revient seule au cadre choisi.
  let demandee = 0, vues = 0, attendu = Date.now();
  const image = f.querySelector('img'), compter = () => { vues++; };
  image.addEventListener('load', compter);
  while (!fini && ouvert && f.isConnected) {
    try {
      const pret = !zone.hidden;
      if (!document.hidden && (!pret || Date.now() - demandee > 15000)) {
        if (Date.now() - demandee > 15000) { await appel('/api/viser/' + face, '1'); demandee = Date.now(); }
        const r = await appel('/api/etat');
        if (fini) break;
        if (r.ok) montrerEtat(await r.json());
      }
      const entiere = f.dataset.cadrage === ENTIER && f.dataset.active === '1';
      if (!entiere) { vues = 0; if (pret) { montrer(false); geste = null; attendu = Date.now(); aide.textContent = 'La caméra passe à la vue entière…'; } }
      // La première photo reçue peut encore montrer l'ancien cadre.
      else if (!pret && (vues >= 2 || actuel === ENTIER && image.src)) {
        const [vl, vh] = f.dataset.visible.split(',').map(Number);
        part = angle % 180 ? [vh, vl] : [vl, vh];
        if (!c) c = actuel === ENTIER ? { x: .15, y: .15, k: .7 } : Cadre.borner(Cadre.lire(actuel, angle));
        aide.textContent = AIDE; montrer(true); dessiner();
      }
    } catch { /* signalé par boucleEtat */ }
    if (zone.hidden && Date.now() - attendu > 20000) aide.textContent = 'La vue entière n\'arrive pas. Patientez, ou touchez « Annuler ».';
    await pause(500);
  }
  image.removeEventListener('load', compter);
  if (!fini) finir();
}

/** Quadrillage posé sur l'image et tourné avec elle : les cases restent dans le repère du capteur. */
function modifierZones(f, face, masque = false) {
  if (f.querySelector('.outils')) return;
  loupes.get(f).entier();
  // Les cases sont placées sur la photo, plus haute que la vidéo.
  arreterDirect(f);
  const COL = masque ? 16 : 32, LIG = COL * 3 / 4, legende = f.querySelector('figcaption');
  const grille = document.createElement('div'), outils = document.createElement('div'), aide = document.createElement('p'), actions = document.createElement('div');
  grille.className = 'grille'; grille.setAttribute('role', 'group'); grille.setAttribute('aria-label', masque ? 'Parties de l\'image à masquer' : 'Zones de détection');
  if (masque) grille.classList.add('masque');
  const cases = [...(masque ? f.dataset.voile : f.dataset.zones)].map((v, n) => {
    const c = document.createElement('button');
    c.type = 'button'; c.tabIndex = n ? -1 : 0;
    c.setAttribute('aria-pressed', v === '1');
    c.setAttribute('aria-label', `Ligne ${Math.floor(n / COL) + 1}, colonne ${n % COL + 1}`);
    return c;
  });
  grille.style.gridTemplate = `repeat(${LIG}, 1fr) / repeat(${COL}, 1fr)`;
  grille.append(...cases);
  // Les cases couvrent toujours la vue entière : celles hors du cadre filmé débordent de l'image et ne se touchent pas.
  const [cx, cy, cote] = f.dataset.cadrage.split(',').map(Number), libres = cases.map((_, n) => dansCadre(n, f.dataset.cadrage, COL));
  grille.style.left = -cx / cote * 100 + '%'; grille.style.top = -cy / cote * 100 + '%'; grille.style.right = grille.style.bottom = 'auto';
  grille.style.width = grille.style.height = 1000 / cote * 100 + '%';
  cases.forEach((c, n) => { c.disabled = !libres[n]; c.tabIndex = n === libres.indexOf(true) ? 0 : -1; });
  const active = c => c.getAttribute('aria-pressed') === 'true';
  const regler = (c, v) => { c.setAttribute('aria-pressed', v); valider.disabled = !masque && !cases.some((x, n) => libres[n] && active(x)); };
  let peindre = null, dernier = null;
  grille.addEventListener('pointerdown', e => {
    const c = e.target.closest('.grille button'); if (!c) return;
    e.preventDefault(); peindre = !active(c); dernier = e; regler(c, peindre); grille.setPointerCapture(e.pointerId);
  });
  grille.addEventListener('pointermove', e => {
    if (peindre === null) return;
    // Un geste rapide saute des cases : on suit tout le trajet, tous les 6 pixels.
    const dx = e.clientX - dernier.clientX, dy = e.clientY - dernier.clientY, pas = Math.max(1, Math.ceil(Math.hypot(dx, dy) / 6));
    for (let i = 1; i <= pas; i++) {
      const c = document.elementFromPoint(dernier.clientX + dx * i / pas, dernier.clientY + dy * i / pas);
      if (c && c.parentElement === grille && !c.disabled) regler(c, peindre);
    }
    dernier = e;
  });
  for (const n of ['pointerup', 'pointercancel']) grille.addEventListener(n, () => { peindre = null; });
  grille.addEventListener('keydown', e => {
    const n = cases.indexOf(e.target), pas = { ArrowRight: 1, ArrowLeft: -1, ArrowDown: COL, ArrowUp: -COL }[e.key];
    if (n < 0) return;
    if (e.key === ' ' || e.key === 'Enter') { e.preventDefault(); regler(cases[n], !active(cases[n])); return; }
    if (!pas) return;
    e.preventDefault();
    const m = n + pas;
    if (m < 0 || m >= COL * LIG || !libres[m] || (Math.abs(pas) === 1 && Math.floor(m / COL) !== Math.floor(n / COL))) return;
    cases[n].tabIndex = -1; cases[m].tabIndex = 0; cases[m].focus();
  });
  const bouton = (texte, classe, action) => { const b = document.createElement('button'); b.textContent = texte; b.className = classe; b.addEventListener('click', action); actions.append(b); return b; };
  const finir = () => { grille.remove(); outils.remove(); legende.hidden = false; };
  aide.className = 'aide';
  aide.textContent = masque ? 'Touchez ou glissez sur les maisons voisines. Les cases foncées seront masquées dans le direct, les photos et les nouvelles vidéos, et rien n\'y sera détecté : une personne qui passe devant sera masquée aussi. Les anciennes vidéos ne changent pas. Si la caméra bouge, refaites ce réglage.' : 'Touchez ou glissez sur les cases. Vert : surveillé. Sombre : ignoré. Une personne ou un véhicule compte si l\'endroit où il touche le sol est vert : pour une route, assombrissez la chaussée.';
  const valider = bouton('Enregistrer', '', async () => {
    const r = await appel((masque ? '/api/voile/' : '/api/zones/') + face, cases.map(c => active(c) ? '1' : '0').join(''));
    if (r.ok) { finir(); montrerEtat(await r.json()); } else $('message').textContent = masque ? 'Masque non enregistré.' : 'Zones non enregistrées.';
  });
  bouton('Tout', 'second', () => cases.forEach((c, n) => { if (libres[n]) regler(c, true); }));
  bouton('Aucune', 'second', () => cases.forEach((c, n) => { if (libres[n]) regler(c, false); }));
  bouton('Annuler', 'second', finir);
  actions.className = 'actions'; outils.className = 'outils'; outils.append(aide, actions);
  f.querySelector('.plan').append(grille); legende.hidden = true; f.append(outils);
}

/** Vrai si la case [n] du quadrillage touche la partie filmée. */
function dansCadre(n, cadrage, col) {
  const [x, y, c] = cadrage.split(',').map(Number), l = 1000 / col, h = l * 4 / 3, a = n % col * l, b = Math.floor(n / col) * h;
  return a < x + c - 0.5 && a + l > x + 0.5 && b < y + c - 0.5 && b + h > y + 0.5;
}

async function commander(chemin) { const r = await appel(chemin, ''); if (r.ok) montrerEtat(await r.json()); }

function montrerEtat(s) {
  $('version').textContent = s.version;
  if (consultation !== !!s.consultation) { consultation = !!s.consultation; document.body.classList.toggle('consultation', consultation); if (consultation) choisirPlusieurs(false); if (!$('page-reglages').hidden) montrerAppareils(); }
  for (const c of document.querySelectorAll('#capteurs input')) {
    const absent = !s.disponibles.includes(c.value);
    c.checked = s.choisis.includes(c.value);
    // Au moins un capteur reste choisi.
    c.disabled = (!c.checked && (absent || s.choisis.length >= 2)) || (c.checked && s.choisis.length === 1);
    c.parentElement.title = absent ? 'Non disponible sur ce téléphone' : '';
  }
  $('armer').textContent = s.arme ? 'Désactiver' : 'Activer la surveillance'; $('armer').className = s.arme ? 'second' : '';
  $('armer').dataset.action = s.arme ? '/api/desarmer' : '/api/armer';
  $('detecterSon').checked = s.detectionSon !== 'coupe';
  $('sonVideo').checked = s.sonVideo;
  const capte = s.arme && s.etatMicro === 'actif' && s.fond > -99;
  $('ecouteEnCours').hidden = !capte;
  $('ecouteEnCours').textContent = capte ? `Bruit de fond ${s.fond} dB · plus fort depuis 4 s : ${s.pointe} dB` +
    (s.detectionSon !== 'coupe' ? ` · alerte au-dessus de ${s.seuil} dB` : '') +
    (s.dernierBruit ? ` · dernier bruit détecté à ${new Date(s.dernierBruit).toLocaleTimeString('fr-FR')}` : '') : '';
  $('sensibilite').disabled = s.detectionSon === 'coupe';
  $('aideSensibilite').textContent = s.detectionSon === 'coupe' ? 'Activez « Alerter et filmer en cas de bruit » pour régler la sensibilité.' : AIDES_BRUIT[s.detectionSon] || '';
  if (s.detectionSon !== 'coupe' && document.activeElement !== $('sensibilite')) $('sensibilite').value = s.detectionSon;
  for (const n of ['avant', 'apres']) if (document.activeElement !== $(n)) $(n).value = s[n];
  if (document.activeElement !== $('coin')) $('coin').value = s.coin;
  if (document.activeElement !== $('vision')) $('vision').value = s.vision;
  $('aideVision').textContent = AIDES_VISION[s.vision] || '';
  montrerNettete(s);
  if (document.activeElement !== $('garder')) $('garder').value = s.tri;
  montrerPlace(s.stockage);
  $('aideGarder').textContent = s.tri === 'utiles'
    ? 'Un mouvement sans personne ni véhicule reconnu ne laisse aucune vidéo : une personne non reconnue ne laisserait aucune trace. Les bruits, les enregistrements demandés et les changements brusques de toute l’image sont toujours gardés.'
    : 'Tout est gardé, ce qui permet de vérifier que la reconnaissance n’oublie personne.';
  const go = o => (o / 1e9).toFixed(1).replace('.', ',') + ' Go', k = s.stockage;
$('texteVideos').textContent = `${k.clips} · ${go(k.octets)} sur ${go(k.octetsMax)}`;
  $('texteArchives').textContent = `${k.archives} · ${go(k.octetsArchives)} sur ${go(k.archivesMax)}`;
  $('placeVideos').max = k.octetsMax; $('placeVideos').value = k.octets; $('placeArchives').max = k.archivesMax; $('placeArchives').value = k.octetsArchives;
  $('regleRotation').textContent = `Les vidéos s'effacent après ${k.jours} jours. Si la place manque, celles sans personne ni véhicule partent d'abord, de la plus ancienne à la plus récente. Les archives ne s'effacent jamais.`;
  $('pastille').textContent = s.arme ? 'Activée' : 'Désactivée'; $('pastille').className = s.arme ? 'active' : '';
  $('vide').hidden = s.arme;
  const faces = s.arme ? s.cameras : [];
  for (const f of [...$('vues').children]) if (!faces.some(c => c.face === f.dataset.face)) { arreterDirect(f); f.remove(); }
  for (const c of faces) {
    const f = [...$('vues').children].find(x => x.dataset.face === c.face) || creerVue(c.face);
    f.querySelector('.plan').className = 'plan r' + c.rotation;
    f.querySelector('.cadre').classList.toggle('vertical', c.rotation % 180 !== 0);
    const cadrage = c.cadrage || '0,0,1000', cote = +cadrage.split(',')[2], vues = [...c.zones].filter((_, n) => dansCadre(n, cadrage, 32));
    const part = Math.round(vues.filter(x => x === '1').length / vues.length * 100);
    f.querySelector('span').textContent = NOMS[c.face] + (c.etat === 'camera active' ? '' : ` : ${c.etat}`) + (cote < 1000 ? ` · cadrée ×${(1000 / cote).toFixed(1).replace('.', ',')}` : '') + (part === 0 ? ' · rien de surveillé dans ce cadre' : part < 100 ? ` · zones ${part} %` : '') + ((c.voile || '').includes('1') ? ' · masque' : '');
    const son = f.querySelector('.son');
    son.hidden = !s.sonVideo || s.etatMicro !== 'actif' || !window.MediaSource;
    if (son.hidden && son.getAttribute('aria-pressed') === 'true') ecouterDirect(f, false);
    if (c.voulu && c.voulu !== cadrage && c.etat === 'ouverture') f.querySelector('span').textContent = NOMS[c.face] + ' : cadrage en cours…';
    f.dataset.cadrage = cadrage; f.dataset.voulu = c.voulu || cadrage; f.dataset.active = c.etat.startsWith('camera active') ? '1' : ''; f.dataset.visible = (c.visible || [1, 1]).join(','); f.dataset.rotation = c.rotation;
    f.dataset.zones = c.zones; f.dataset.voile = c.voile || '0'.repeat(192);
  }
  $('enregistrer').disabled = !s.arme;
  $('etat').textContent = `${s.arme ? (s.reconnaissance === false ? 'Active, mais la reconnaissance est en panne : alerte à chaque mouvement.' : 'Active : alerte si une personne ou un véhicule bouge. Les autres mouvements sont filmés sans alerte.') : 'Coupée : aucune alerte de mouvement.'} Batterie ${s.batterie} % (${s.secteur ? 'sur secteur' : 'débranchée'}), ${s.temperature} °C${['', ' (chaud : analyses espacées)', ' (trop chaud : analyses espacées, une seule caméra)'][s.chaleur || 0]} · ${s.libre_go} Go libres` + (s.arme ? ` · micro ${s.detectionSon !== 'coupe' || s.sonVideo ? s.etatMicro : 'coupé'}` : '');
}

async function lireListe() {
  const e = await appel('/api/etat'), l = await appel('/api/clips');
  if (!e.ok || !l.ok) return;
  // Version lue avant la liste : un ajout entre les deux provoque au pire une relecture.
  listeConnue = (await e.json()).stockage.version;
  clips = await l.json();
  oublierMinis(new Set(clips.map(c => c.id)));
  montrerClips();
}

async function boucleEtat() {
  while (ouvert) {
    // Page cachée : rien à afficher, la caméra et la liaison se reposent.
    if (document.hidden) { await pause(1000); continue; }
    try {
      const r = await appel('/api/etat');
      let version = '';
      if (r.ok) { const s = await r.json(); montrerEtat(s); version = s.stockage.version; }
      // La liste n'est relue que si elle a changé : elle peut compter des milliers de vidéos.
      if (r.ok && version !== listeConnue) await lireListe();
      if (ouvert) $('message').textContent = '';
    } catch { $('message').textContent = 'La caméra ne répond plus.'; }
    await pause(5000);
  }
}

/** Vidéo en direct de chaque caméra : liaison en cours, prochain essai, réserve de lecture en secondes. */
const directs = new WeakMap();
const etatDirect = f => { if (!directs.has(f)) directs.set(f, { arret: null, prochain: 0, attente: 60000, echecs: 0 }); return directs.get(f); };

function arreterDirect(f) { const e = etatDirect(f); if (e.arret) { e.voulu = true; e.arret.abort(); } }

function ecouterDirect(f, actif) {
  for (const x of $('vues').children) {
    const b = x.querySelector('.son'), oui = actif && x === f;
    if ((b.getAttribute('aria-pressed') === 'true') === oui) continue;
    b.setAttribute('aria-pressed', oui); b.textContent = oui ? 'Couper le son' : 'Écouter';
    x.querySelector('video').muted = !oui;
    // Le son n'est demandé à la caméra que s'il est écouté.
    if (oui) { etatDirect(x).prochain = 0; arreterDirect(x); }
  }
}

/** Remplace les photos par la vidéo tant que la liaison suit. Sinon les photos reviennent, et la vidéo est réessayée plus tard. */
async function suivreDirect(f) {
  const e = etatDirect(f), v = f.querySelector('video'), info = f.querySelector('.liaison'), Source = window.MediaSource;
  if (e.arret || !Source || e.impossible || Date.now() < e.prochain) return;
  const arret = e.arret = new AbortController(), depart = Date.now(), son = f.querySelector('.son').getAttribute('aria-pressed') === 'true';
  let url = '', lent = false, marge = 0.7, calme = Date.now(), blocages = [];
  e.voulu = false;
  const joue = () => { f.classList.add('film'); info.hidden = true; f.querySelector('.cadre').classList.toggle('cine', v.videoWidth > v.videoHeight * 1.5); };
  // Chaque arrêt augmente la réserve ; trop d'arrêts faute d'images : la liaison ne suit pas.
  const bloque = () => {
    if (!f.classList.contains('film') || v.seeking || Date.now() - calme < 1000) return;
    calme = Date.now(); marge = Math.min(3, marge + 0.6);
    // Des images attendent encore : c'est ce téléphone qui est occupé, pas la liaison.
    const n = v.buffered.length;
    if (!n || v.buffered.end(n - 1) - v.currentTime < 0.15) blocages = [...blocages.filter(t => calme - t < 20000), calme];
  };
  v.addEventListener('playing', joue); v.addEventListener('waiting', bloque);
  try {
    const garde = setTimeout(() => arret.abort(), 20000);
    const r = await appel('/api/direct/' + f.dataset.face + (son ? '/son' : ''), undefined, {}, { signal: arret.signal }).finally(() => clearTimeout(garde));
    if (!r.ok) throw new Error('direct indisponible');
    const lire = decouper(r.body.getReader(), arret, 10000);
    const morceau = async () => { const t = await lire(4); return t && lire(new DataView(t.buffer, t.byteOffset, 4).getUint32(0)); };
    const tete = await morceau();
    if (!tete) throw new Error('direct arrêté');
    if (!tete.length) { lent = true; return; }
    const genre = Video2.type(tete);
    if (!Source.isTypeSupported(genre)) { e.impossible = true; return; }
    const source = new Source(); url = URL.createObjectURL(source);
    const ouverte = new Promise(ok => source.addEventListener('sourceopen', ok, { once: true }));
    v.src = url; await ouverte;
    const tampon = source.addSourceBuffer(genre);
    const faire = action => new Promise((ok, refus) => {
      const fin = () => { tampon.removeEventListener('updateend', fin); tampon.removeEventListener('error', ko); arret.signal.removeEventListener('abort', ko); ok(); };
      const ko = () => refus(new Error('lecture impossible'));
      tampon.addEventListener('updateend', fin); tampon.addEventListener('error', ko); arret.signal.addEventListener('abort', ko);
      action();
    });
    await faire(() => tampon.appendBuffer(tete));
    let meilleur = Infinity;
    for (let o; (o = await morceau());) {
      if (!o.length) { lent = true; return; }
      await faire(() => tampon.appendBuffer(o));
      const n = tampon.buffered.length;
      if (!n) continue;
      const fin = tampon.buffered.end(n - 1), debut = tampon.buffered.start(n - 1), retard = performance.now() / 1000 - fin;
      meilleur = Math.min(meilleur, retard);
      // La vidéo arrive de plus en plus tard : elle ne montrerait plus ce qui se passe.
      if (retard - meilleur > 4 || blocages.length > 5) { lent = true; return; }
      const reste = fin - v.currentTime;
      // Sans arrêt depuis un moment, la réserve diminue : l'image se rapproche du direct.
      if (marge > 0.7 && Date.now() - calme > 15000) { marge = Math.max(0.7, marge - 0.3); calme = Date.now(); }
      if (v.currentTime < debut || reste > marge + 2.5) { calme = Date.now(); v.currentTime = Math.max(debut, fin - marge); }
      else v.playbackRate = reste > marge + 0.4 ? 1.1 : reste < marge * 0.4 ? 0.95 : 1;
      if (v.paused) v.play().catch(() => {});
      if (v.currentTime - tampon.buffered.start(0) > 20) await faire(() => tampon.remove(0, v.currentTime - 8));
      if (Date.now() - depart > 60000) { e.attente = 60000; e.echecs = 0; }
    }
  } catch { /* la suite est décidée ci-dessous */ } finally {
    arret.abort();
    v.removeEventListener('playing', joue); v.removeEventListener('waiting', bloque);
    f.classList.remove('film'); f.querySelector('.cadre').classList.remove('cine');
    v.removeAttribute('src'); v.load(); if (url) URL.revokeObjectURL(url);
    if (e.voulu) e.prochain = 0;
    else if (lent || ++e.echecs > 3) {
      e.prochain = Date.now() + e.attente; e.attente = Math.min(480000, e.attente * 2);
      if (lent) { info.textContent = 'Liaison lente : photos successives'; info.hidden = false; }
    } else e.prochain = Date.now() + 2000;
    if (son && lent) ecouterDirect(f, false);
    e.arret = null;
  }
}

async function boucleDirect() {
  while (ouvert) {
    const visible = !document.hidden && !$('page-direct').hidden;
    for (const f of $('vues').children) if (!visible) arreterDirect(f); else if (!f.querySelector('.outils')) suivreDirect(f);
    if (visible) await Promise.all([...$('vues').children].filter(f => !f.classList.contains('film')).map(async f => {
      try {
        const r = await appel('/api/image/' + f.dataset.face);
        if (!r.ok) return;
        const i = f.querySelector('img'), ancienne = i.src;
        i.src = URL.createObjectURL(await r.blob());
        if (ancienne) URL.revokeObjectURL(ancienne);
      } catch { /* signalé par boucleEtat */ }
    }));
    await pause(250);
  }
}

const dateClip = id => { const m = id.match(/(\d{4})(\d\d)(\d\d)-(\d\d)(\d\d)(\d\d)/); return `${m[3]}/${m[2]}/${m[1]} à ${m[4]}:${m[5]}:${m[6]}`; };
const choisis = () => [...document.querySelectorAll('#clips input:checked')].map(c => c.value);

const selection = () => $('page-videos').classList.contains('selection');
const estArchive = id => !!clips.find(c => c.id === id)?.archive;

function choisirPlusieurs(actif) {
  if (consultation) actif = false;
  $('page-videos').classList.toggle('selection', actif);
  $('selection').setAttribute('aria-pressed', actif);
  $('selection').textContent = actif ? 'Terminer' : 'Sélectionner';
  if (!actif) for (const x of document.querySelectorAll('#clips input:checked')) x.checked = false;
  majSelection();
}

function majSelection() {
  const ids = choisis(), n = ids.length, total = document.querySelectorAll('#clips input').length;
  $('selection').hidden = !total || consultation;
  $('gestion').hidden = !selection();
  const tousArchives = n > 0 && ids.every(estArchive);
  $('archiver').disabled = $('supprimer').disabled = !n;
  $('archiver').textContent = (tousArchives ? 'Désarchiver' : 'Archiver') + (n ? ` (${n})` : '');
  $('archiver').dataset.retirer = tousArchives ? '1' : '';
  $('supprimer').textContent = n ? `Supprimer (${n})` : 'Supprimer';
  $('tout').textContent = n && n === total ? 'Aucune' : 'Toutes';
}

function nomJour(id) {
  const d = new Date(+id.slice(0, 4), id.slice(4, 6) - 1, +id.slice(6, 8)), auj = new Date();
  const ecart = Math.round((new Date(auj.getFullYear(), auj.getMonth(), auj.getDate()) - d) / 864e5);
  if (ecart === 0) return 'Aujourd\'hui';
  if (ecart === 1) return 'Hier';
  const t = d.toLocaleDateString('fr-FR', { weekday: 'long', day: 'numeric', month: 'long', ...(d.getFullYear() !== auj.getFullYear() && { year: 'numeric' }) });
  return t[0].toUpperCase() + t.slice(1);
}

function montrerClips() {
  const archives = $('voirArchives').getAttribute('aria-pressed') === 'true';
  const gardes = new Set(choisis()), tri = $('tri').value, filtre = !!($('filtreCause').value || $('filtreCamera').value),
    voulus = filtrerClips(clips, { archives, cause: $('filtreCause').value, camera: $('filtreCamera').value, tri }), liste = voulus.slice(0, montres);
  $('plus').hidden = voulus.length <= montres;
  $('plus').textContent = `Afficher plus (${voulus.length - liste.length} restantes)`;
  $('compte').textContent = filtre ? `${voulus.length} vidéo${voulus.length > 1 ? 's' : ''} sur ${archives ? clips.filter(c => c.archive).length : clips.length}` : '';
  const parGroupe = tri === 'cause' || tri === 'camera';
  const titre = c => tri === 'cause' ? nomCauses(c.causes) : tri === 'camera' ? nomCamera(c.camera) : nomJour(c.id);
  const lignes = [], jour = c => c && (parGroupe ? titre(c) : c.id.slice(0, 8));
  liste.forEach((c, n) => {
    const premier = jour(c) !== jour(liste[n - 1]), dernier = jour(c) !== jour(liste[n + 1]);
    if (premier) { const t = document.createElement('li'); t.className = 'jour'; t.textContent = titre(c); lignes.push(t); }
    const date = dateClip(c.id), face = NOMS[c.camera];
    const li = document.createElement('li'), k = document.createElement('input'), b = document.createElement('button'), t = document.createElement('span'), d = document.createElement('small');
    li.className = 'clip' + (premier ? ' premier' : '') + (dernier ? ' dernier' : '');
    k.type = 'checkbox'; k.value = c.id; k.checked = gardes.has(c.id); k.setAttribute('aria-label', `Sélectionner la vidéo du ${date}`); k.addEventListener('change', majSelection);
    d.textContent = [face, `${(c.octets / 1e6).toFixed(1).replace('.', ',')} Mo`, c.archive && 'Archivée'].filter(Boolean).join(' · ');
    t.append((parGroupe ? date : date.slice(-8)) + '  ');
    for (const x of c.causes) { const e = document.createElement('span'); e.className = 'etiquette ' + x; e.textContent = intitules({ causes: [x], types: c.types }).join(', '); t.append(e); }
    t.append(d);
    b.className = 'lecture'; b.append(t); b.setAttribute('aria-label', `Lire la vidéo du ${date}, ${intitules(c).join(', ') || nomCauses([])}, ${d.textContent}`);
    b.addEventListener('click', () => { if (selection()) { k.checked = !k.checked; majSelection(); } else lire(c.id, b); });
    const v = document.createElement('button');
    v.className = 'vignette'; v.append(miniature(c));
    v.setAttribute('aria-label', c.mini || c.photo ? `Agrandir la photo de la vidéo du ${date}` : `Lire la vidéo du ${date}`);
    v.addEventListener('click', () => { if (selection()) { k.checked = !k.checked; majSelection(); } else if (c.mini || c.photo) agrandir(c); else lire(c.id, v); });
    const outil = (nom, libelle, action) => {
      const o = document.createElement('button');
      o.className = 'outil'; o.append(icone(nom)); o.setAttribute('aria-label', `${libelle} la vidéo du ${date}`); o.title = libelle;
      o.addEventListener('click', () => action(o)); return o;
    };
    const a = outil('archive', c.archive ? 'Désarchiver' : 'Archiver', () => archiver([c.id], c.archive));
    a.setAttribute('aria-pressed', c.archive); a.classList.add('reserve');
    li.append(k, v, b, a, outil('telecharger', 'Télécharger', o => telecharger(c.id, o)));
    lignes.push(li);
  });
  if (!liste.length) { const li = document.createElement('li'); li.className = 'vide'; li.textContent = filtre ? 'Aucune vidéo ne correspond à ces filtres.' : archives ? 'Aucune archive. Touchez le marque-page d\'une vidéo pour la garder.' : 'Aucune vidéo pour le moment.'; lignes.push(li); }
  guetteur.disconnect();
  $('clips').replaceChildren(...lignes);
  for (const i of document.querySelectorAll('#clips img:not([src])')) guetteur.observe(i);
  majSelection();
}

function demander(titre, detail, action, classe) {
  return new Promise(f => {
    const d = $('confirmer');
    $('t-confirmer').textContent = titre; $('d-confirmer').textContent = detail;
    $('oui').textContent = action; $('oui').className = classe;
    $('oui').onclick = () => { d.close('oui'); }; $('non').onclick = () => { d.close(''); };
    d.returnValue = ''; d.onclose = () => f(d.returnValue === 'oui');
    d.showModal(); $('non').focus();
  });
}

$('tout').addEventListener('click', () => {
  const c = [...document.querySelectorAll('#clips input')], v = !c.every(x => x.checked);
  c.forEach(x => { x.checked = v; }); majSelection();
});

$('plus').addEventListener('click', () => { montres += 100; montrerClips(); });
for (const n of ['voirToutes', 'voirArchives']) $(n).addEventListener('click', () => {
  for (const m of ['voirToutes', 'voirArchives']) $(m).setAttribute('aria-pressed', m === n);
  montres = 100; montrerClips();
});
for (const n of ['filtreCause', 'filtreCamera', 'tri']) $(n).addEventListener('change', () => { montres = 100; montrerClips(); });
$('selection').addEventListener('click', () => choisirPlusieurs(!selection()));

/** Appui d'environ deux secondes sur une vidéo : ouvre la sélection et coche cette vidéo. Un doigt qui glisse fait défiler la liste. */
const APPUI = 1800;
let appui = null, clicAvale = 0;
function finirAppui() {
  if (!appui) return;
  clearTimeout(appui.attente); appui.ligne.classList.remove('appui'); appui = null;
}
$('clips').addEventListener('pointerdown', e => {
  finirAppui(); clicAvale = 0;
  const ligne = e.target.closest('li.clip');
  if (!ligne || selection() || !e.isPrimary || e.button || e.target.closest('.outil')) return;
  const id = ligne.querySelector('input').value;
  ligne.classList.add('appui');
  appui = { ligne, x: e.clientX, y: e.clientY, attente: setTimeout(() => {
    finirAppui();
    // La liste a pu être redessinée pendant l'appui.
    const k = [...document.querySelectorAll('#clips input')].find(x => x.value === id);
    if (!k) return;
    clicAvale = 1;
    choisirPlusieurs(true); k.checked = true; majSelection();
    if (navigator.vibrate) navigator.vibrate(30);
  }, APPUI) };
});
addEventListener('pointermove', e => { if (appui && Math.hypot(e.clientX - appui.x, e.clientY - appui.y) > 12) finirAppui(); });
for (const n of ['pointerup', 'pointercancel', 'blur']) addEventListener(n, finirAppui);
// Lever le doigt ne doit pas décocher la vidéo qui vient d'être choisie.
$('clips').addEventListener('click', e => { if (clicAvale) { clicAvale = 0; e.preventDefault(); e.stopPropagation(); } }, true);
$('clips').addEventListener('contextmenu', e => { if (e.target.closest('li.clip')) e.preventDefault(); });

/** Une archive n'est jamais effacée, ni par la rotation ni à la main, tant que ce statut n'est pas retiré. */
$('archiver').addEventListener('click', () => archiver(choisis(), !!$('archiver').dataset.retirer));
async function archiver(ids, retrait) {
  const n = ids.length, chemin = retrait ? '/api/desarchiver' : '/api/archiver';
  if (!n || (retrait && !await demander(n > 1 ? `Retirer ${n} vidéos des archives ?` : 'Retirer cette vidéo des archives ?', 'La caméra pourra l\'effacer, tout de suite si elle est trop ancienne.', 'Retirer', ''))) return;
  try {
    let faits = 0, plein = false;
    for (let i = 0; i < n; i += 100) {
      const r = await appel(chemin, ids.slice(i, i + 100).join('\n'));
      if (!r.ok) throw new Error('refusé par la caméra');
      const j = await r.json(); faits += j.faits; plein = plein || !!j.plein;
    }
    choisirPlusieurs(false);
    await lireListe();
    $('avis').textContent = plein ? `Place réservée aux archives pleine : ${faits} archivée(s) sur ${n}. Téléchargez puis retirez d'anciennes archives.` : retrait ? 'Statut d\'archive retiré.' : 'Vidéo(s) archivée(s) : elles ne seront plus effacées.';
  } catch (x) { $('avis').textContent = 'Archivage impossible : ' + x.message; }
}

$('supprimer').addEventListener('click', async () => {
  const tous = choisis(), ids = tous.filter(id => !estArchive(id)), n = ids.length;
  $('avis').textContent = tous.length > n ? 'Les vidéos archivées sont protégées : retirez d\'abord leur statut d\'archive.' : '';
  if (!n || !await demander(n > 1 ? `Supprimer ${n} vidéos ?` : 'Supprimer cette vidéo ?', 'Cette action est définitive.', 'Supprimer', 'danger')) return;
  try {
    for (let i = 0; i < n; i += 100) if (!(await appel('/api/supprimer', ids.slice(i, i + 100).join('\n'))).ok) throw new Error('refusée par la caméra');
    if (ids.includes(idLu)) fermerLecteur();
    choisirPlusieurs(false);
    await lireListe();
  } catch (e) { $('message').textContent = 'Suppression impossible : ' + e.message; }
});

/** Reçoit une vidéo et la déchiffre. Une liaison figée ou coupée reprend où elle en était. [avance] reçoit les octets reçus et le total ; s'il rend faux, tout s'arrête. */
async function obtenir(id, avance = () => true) {
  let morceaux = [], recus = 0, total = 0, echecs = 0;
  while (true) {
    const arret = new AbortController(), depart = recus;
    let garde = setTimeout(() => arret.abort(), 60000), absent = false;
    try {
      const r = await appel('/api/clip/' + id, undefined, recus ? { Range: `bytes=${recus}-` } : {}, { signal: arret.signal });
      if (!r.ok) { absent = true; throw new Error('clip indisponible'); }
      const t = r.status === 206 ? +(r.headers.get('Content-Range') || '').split('/')[1] : +r.headers.get('Content-Length');
      // Vidéo encore en cours d'écriture, ou serveur sans reprise : on repart du début.
      if (r.status !== 206 || t !== total) { if (r.status === 206) { morceaux = []; recus = total = 0; continue; } morceaux = []; recus = 0; }
      total = t;
      const l = r.body.getReader();
      while (true) {
        const { done, value } = await l.read();
        if (done) break;
        clearTimeout(garde); garde = setTimeout(() => arret.abort(), 30000);
        morceaux.push(value); recus += value.length;
        if (avance(recus, total) === false) { absent = true; throw new Error('lecture annulée'); }
      }
      if (recus < total) throw new Error('liaison coupée');
      break;
    } catch (e) {
      if (absent || !ouvert) throw e;
      echecs = recus > depart ? 1 : echecs + 1;
      if (echecs > 3) throw new Error('la liaison avec la caméra est trop instable. Réessayez.');
      if (avance(recus, total, true) === false) throw new Error('lecture annulée');
      await pause(1500);
    } finally { clearTimeout(garde); arret.abort(); }
  }
  return dechiffrer(id, await new Blob(morceaux).arrayBuffer());
}

/** Dans l'application Android, le fichier passe par le pont « Telechargement » ; ailleurs, par le navigateur. */
async function telecharger(id, bouton) {
  if (!await demander('Télécharger sans chiffrement ?', 'La copie sera lisible par toute personne ou application ayant accès à vos fichiers.', 'Télécharger', '')) return;
  if (occupe) { $('avis').textContent = 'Un téléchargement est déjà en cours.'; return; }
  bouton.disabled = true; occupe = true;
  try { $('avis').textContent = await copier(id); }
  catch (e) { $('avis').textContent = 'Téléchargement impossible : ' + (e.message || 'clip altéré'); }
  finally { bouton.disabled = false; occupe = false; }
}

/** Le pont n'écrit qu'un fichier à la fois. */
let occupe = false;
const nomFichier = id => `sentinelle-${id}.mp4`;

/** Déchiffre une vidéo et l'enregistre. Rend le message à afficher. */
async function copier(id) {
    const nom = nomFichier(id), recu = await obtenir(id), clair = new Uint8Array(recu), reserve = recu.incomplete ? ` ${INTERROMPU}` : '';
    const pont = window.Telechargement;
    if (pont) {
      if (!pont.commencer(nom)) throw new Error('stockage refusé');
      const TAILLE = 393216;
      for (let i = 0; i < clair.length; i += TAILLE) {
        const m = clair.subarray(i, i + TAILLE); let s = '';
        for (let k = 0; k < m.length; k += 8192) s += String.fromCharCode.apply(null, m.subarray(k, k + 8192));
        if (!pont.ajouter(btoa(s))) throw new Error('écriture interrompue');
      }
      if (!pont.terminer()) throw new Error('écriture interrompue');
      return `Vidéo enregistrée dans Téléchargements/OldPhoneCam : ${nom}${reserve}`;
    }
    const a = document.createElement('a'), u = URL.createObjectURL(new Blob([clair], { type: 'video/mp4' }));
    a.href = u; a.download = nom; a.click();
    setTimeout(() => URL.revokeObjectURL(u), 60000);
    return 'Téléchargement lancé.' + reserve;
}

/** Vidéos commencées entre deux dates « AAAA-MM-JJTHH:MM », minutes comprises, à l'heure de la caméra. */
function surPeriode(liste, debut, fin) {
  const nombre = t => t.replace(/\D/g, '').slice(0, 12), d = nombre(debut), f = nombre(fin);
  if (d.length < 12 || f.length < 12) return [];
  return liste.filter(c => { const t = c.id.slice(0, 8) + c.id.slice(9, 13); return t >= d && t <= f; });
}
const taille = o => o >= 1e9 ? `${(o / 1e9).toFixed(1).replace('.', ',')} Go` : `${Math.max(1, Math.round(o / 1e6))} Mo`;
const pluriel = n => `${n} vidéo${n > 1 ? 's' : ''}`;
let lot = null;

function choixPeriode() {
  const l = $('avecFiltres').checked ? filtrerClips(clips, { archives: $('voirArchives').getAttribute('aria-pressed') === 'true', cause: $('filtreCause').value, camera: $('filtreCamera').value }) : clips;
  return surPeriode(l, $('debutPeriode').value, $('finPeriode').value);
}
function bilanPeriode() {
  const l = choixPeriode();
  $('bilanPeriode').textContent = $('debutPeriode').value > $('finPeriode').value ? 'La fin est avant le début.' : l.length ? `${pluriel(l.length)}, ${taille(l.reduce((s, c) => s + c.octets, 0))}` : 'Aucune vidéo sur cette période.';
  $('lancerPeriode').disabled = !l.length;
}
function fixerPeriode(jours) {
  const t = d => [d.getFullYear(), d.getMonth() + 1, d.getDate()].map(x => String(x).padStart(2, '0')).join('-'), auj = new Date();
  const jour = n => new Date(auj.getFullYear(), auj.getMonth(), auj.getDate() - n);
  $('debutPeriode').value = t(jour(jours === 7 ? 6 : jours)) + 'T00:00'; $('finPeriode').value = t(jour(jours === 1 ? 1 : 0)) + 'T23:59';
  bilanPeriode();
}
$('ouvrirPeriode').addEventListener('click', () => {
  const filtre = !!($('filtreCause').value || $('filtreCamera').value) || $('voirArchives').getAttribute('aria-pressed') === 'true';
  $('choixFiltres').hidden = !filtre; $('avecFiltres').checked = filtre;
  if ($('debutPeriode').value) bilanPeriode(); else fixerPeriode(0);
  $('periode').showModal();
});
for (const b of document.querySelectorAll('[data-jours]')) b.addEventListener('click', () => fixerPeriode(+b.dataset.jours));
for (const n of ['debutPeriode', 'finPeriode', 'avecFiltres']) for (const e of ['input', 'change']) $(n).addEventListener(e, bilanPeriode);
$('annulerPeriode').addEventListener('click', () => $('periode').close());
$('lancerPeriode').addEventListener('click', () => {
  // De la plus ancienne à la plus récente : la rotation efface d'abord les anciennes.
  const l = choixPeriode().map(c => c.id).sort();
  $('periode').close();
  chargerLot(l);
});

/** Une vidéo à la fois. Celles qui manquent restent dans « lot », pour un nouvel essai. */
async function chargerLot(ids) {
  if (occupe) { $('avis').textContent = 'Un téléchargement est déjà en cours.'; return; }
  const pont = window.Telechargement, rates = [];
  let faites = 0, presentes = 0, suite = 0, raison = '', n = 0;
  occupe = true; lot = { arret: false, reste: [] };
  $('lot').hidden = false; $('arreterLot').hidden = false; $('arreterLot').disabled = false; $('reprendreLot').hidden = $('fermerLot').hidden = true;
  $('avanceeLot').max = ids.length;
  if (pont && pont.veiller) pont.veiller(true);
  try {
    // Après trois échecs de suite, la caméra est sans doute injoignable : inutile d'insister.
    for (; n < ids.length && !lot.arret && ouvert && suite < 3; n++) {
      $('avanceeLot').value = n; $('etatLot').textContent = `${n + 1} sur ${ids.length} : ${dateClip(ids[n])}`;
      if (pont && pont.existe && pont.existe(nomFichier(ids[n]))) { presentes++; continue; }
      try { await copier(ids[n]); faites++; suite = 0; if (!pont) await pause(400); }
      catch (e) { rates.push(ids[n]); suite++; raison = e.message || 'clip altéré'; }
    }
  } finally {
    occupe = false;
    if (pont && pont.veiller) pont.veiller(false);
  }
  lot.reste = rates.concat(ids.slice(n));
  $('avanceeLot').value = ids.length - lot.reste.length;
  $('etatLot').textContent = [`${pluriel(faites)} ${pont ? `enregistrée${faites > 1 ? 's' : ''} dans Téléchargements/OldPhoneCam` : `transmise${faites > 1 ? 's' : ''} au navigateur`}.`,
    presentes && `${pluriel(presentes)} déjà sur ce téléphone.`, lot.reste.length && `${pluriel(lot.reste.length)} non téléchargée${lot.reste.length > 1 ? 's' : ''}${raison ? ` (${raison})` : ''}.`].filter(Boolean).join(' ');
  $('reprendreLot').textContent = lot.arret ? 'Reprendre' : 'Réessayer';
  $('arreterLot').hidden = true; $('fermerLot').hidden = false; $('reprendreLot').hidden = !lot.reste.length;
}
$('arreterLot').addEventListener('click', () => { lot.arret = true; $('arreterLot').disabled = true; $('etatLot').textContent = 'Arrêt après la vidéo en cours…'; });
$('reprendreLot').addEventListener('click', () => chargerLot(lot.reste));
$('fermerLot').addEventListener('click', () => { $('lot').hidden = true; });

/** Grande photo : voir si une vidéo mérite d'être téléchargée, sans la télécharger. */
let vue = null, urlPhoto = null;
/** Appelée par Alertes au bouton Retour. Vrai si la page s'en est servie : fenêtre fermée, ou téléchargement à confirmer. */
function retour() {
  const d = document.querySelector('dialog[open]');
  if (d) { d.close(''); return true; }
  if (!occupe) { if (!selection()) return false; choisirPlusieurs(false); return true; }
  demander('Arrêter le téléchargement ?', 'Quitter cette page interrompt la vidéo en cours. Celles déjà enregistrées restent sur ce téléphone.', 'Arrêter', 'danger')
    .then(ok => { if (ok) window.Telechargement.quitter(); });
  return true;
}
const loupePhoto = pincer($('loupe'), $('photo'), { bouton: false, change: e => {
  $('zoomer').setAttribute('aria-pressed', e.z > 1); $('zoomer').textContent = e.z > 1 ? 'Réduire' : 'Agrandir';
} });
function zoomer(actif, x = .5, y = .5) { loupePhoto.entier(); if (actif) loupePhoto.autour(2.5, x, y); }
async function agrandir(c, garder) {
  vue = c; zoomer(false);
  $('lirePhoto').disabled = $('chargerPhoto').disabled = false;
  $('t-grande').textContent = `${intitules(c).join(', ') || 'Vidéo'}, ${dateClip(c.id)}`;
  $('d-grande').textContent = c.photo ? 'Chargement…' : 'Petite photo seulement : cette vidéo date d\'avant la version 0.17.0.';
  $('photo').alt = `Photo de la détection : ${intitules(c).join(', ') || 'déclencheur non précisé'}`;
  if (!garder) { if (minis.has(c.id)) $('photo').src = minis.get(c.id); else $('photo').removeAttribute('src'); }
  if (!$('grande').open) $('grande').showModal();
  try {
    const nom = c.photo ? 'photo' : 'mini';
    const r = await appel(`/api/${nom}/${c.id}`);
    if (!r.ok) throw new Error('photo indisponible');
    const clair = await dechiffrer(`${c.id}-${nom}`, await r.arrayBuffer());
    if (vue !== c) return;
    if (urlPhoto) URL.revokeObjectURL(urlPhoto);
    urlPhoto = URL.createObjectURL(new Blob([clair], { type: 'image/jpeg' }));
    $('photo').src = urlPhoto;
    if (c.photo) $('d-grande').textContent = [NOMS[c.camera], `vidéo de ${taille(c.octets)}`].filter(Boolean).join(' · ');
  } catch (e) { if (vue === c) $('d-grande').textContent = 'Photo impossible à afficher : ' + (e.message || 'fichier altéré'); }
}
/** Alertes cache la page derrière la photo de la notification jusqu'à cet appel. */
function pageVisible() { if (window.Telechargement && window.Telechargement.afficher) window.Telechargement.afficher(); }

/** Adresse ouverte par une notification : « #alerte/instance/numéro/heure/déclencheur/vidéo ». */
function lireAlerte(h) {
  const m = h.match(/^#alerte\/([0-9a-f]{16})\/(\d+)\/(\d{13})\/([a-z]+)\/([\w-]*)$/);
  return m && { instance: m[1], numero: m[2], heure: +m[3], cause: m[4], souche: m[5] };
}

/** Vidéo de l'alerte. Un bruit n'indique pas la sienne : on prend celle qui était en cours à cette heure. */
function clipDe(a, liste) {
  if (a.souche) return liste.find(c => c.id === a.souche || c.id.startsWith(a.souche + '-'));
  const debut = c => { const m = c.id.match(/^(\d{4})(\d\d)(\d\d)-(\d\d)(\d\d)(\d\d)/); return +new Date(m[1], m[2] - 1, m[3], m[4], m[5], m[6]); };
  return liste.find(c => { const e = a.heure - debut(c); return e >= -5000 && e < 120000; });
}

/** Montre tout de suite la photo de l'alerte. La vidéo devient lisible dès que la caméra l'a enregistrée. */
async function ouvrirAlerte(a) {
  vue = a; zoomer(false);
  const nom = NOMS_TYPES[a.cause] || CAUSES[a.cause] || 'Alerte';
  $('t-grande').textContent = `${nom}, ${new Date(a.heure).toLocaleString('fr-FR')}`;
  $('d-grande').textContent = 'Chargement de la photo…';
  $('photo').alt = `Photo de l'alerte : ${nom}`; $('photo').removeAttribute('src');
  $('lirePhoto').disabled = $('chargerPhoto').disabled = true;
  $('grande').showModal();
  let photo = false;
  const image = (async () => {
    try {
      const pont = window.Telechargement, recue = pont && pont.photo ? pont.photo(`${a.instance}/${a.numero}`) : '';
      let b;
      if (recue) b = new Blob([Uint8Array.from(atob(recue), x => x.charCodeAt(0))], { type: 'image/jpeg' });
      else {
        const r = await appel(`/api/miniature/${a.instance}/${a.numero}`);
        if (!r.ok) return;
        b = await r.blob();
      }
      if (vue !== a) return;
      urlPhoto = URL.createObjectURL(b); $('photo').src = urlPhoto; photo = true;
    } catch { /* la photo de la vidéo la remplacera */ }
  })();
  await Promise.race([image, pause(8000)]);
  if (vue === a && $('photo').src) await $('photo').decode().catch(() => {});
  pageVisible();
  while (ouvert && vue === a) {
    const c = clipDe(a, clips);
    if (c) { agrandir({ ...c, ...decrire(c.id) }, photo); return; }
    if (listeConnue) $('d-grande').textContent = Date.now() - a.heure < 180000 ? 'Vidéo en cours d\'enregistrement…' : 'Vidéo introuvable : elle a été effacée ou n\'a pas été gardée.';
    await pause(1000);
  }
}
$('grande').addEventListener('close', () => {
  vue = null; $('photo').removeAttribute('src');
  if (urlPhoto) URL.revokeObjectURL(urlPhoto);
  urlPhoto = null;
});
$('fermerPhoto').addEventListener('click', () => $('grande').close());
$('lirePhoto').addEventListener('click', () => { const id = vue.id; $('grande').close(); lire(id, $('lirePhoto')); });
$('chargerPhoto').addEventListener('click', () => { const id = vue.id; $('grande').close(); telecharger(id, $('chargerPhoto')); });
$('zoomer').addEventListener('click', () => zoomer(loupePhoto.z === 1));
$('photo').addEventListener('click', e => {
  if (loupePhoto.bouge <= 0.02) zoomer(loupePhoto.z === 1, ...loupePhoto.point(e.clientX, e.clientY));
});

/** Miniatures : chargées quand leur ligne approche de l'écran, trois à la fois, puis gardées en mémoire vive jusqu'à la fermeture. */
const minis = new Map(), attenteMinis = [];
let chargements = 0;
const guetteur = new IntersectionObserver(l => {
  for (const e of l) if (e.isIntersecting) { guetteur.unobserve(e.target); attenteMinis.push(e.target); }
  chargerMinis();
}, { rootMargin: '300px' });

async function chargerMinis() {
  if (chargements >= 3) return;
  const i = attenteMinis.shift();
  if (!i) return;
  const id = i.dataset.id;
  // Ligne remplacée entre-temps : la nouvelle fera sa propre demande.
  if (!i.isConnected || !ouvert) { chargerMinis(); return; }
  chargements++;
  chargerMinis();
  try {
    if (!minis.has(id)) {
      const r = await appel('/api/mini/' + id);
      if (!r.ok) throw new Error('miniature absente');
      const clair = await dechiffrer(id + '-mini', await r.arrayBuffer());
      if (!ouvert) return;
      if (!minis.has(id)) minis.set(id, URL.createObjectURL(new Blob([clair], { type: 'image/jpeg' })));
    }
    i.src = minis.get(id);
  } catch { i.replaceWith(icone('lire')); }
  finally { chargements--; chargerMinis(); }
}

function miniature(c) {
  if (!c.mini) return icone('lire');
  const i = document.createElement('img');
  i.alt = ''; i.dataset.id = c.id;
  if (minis.has(c.id)) i.src = minis.get(c.id);
  return i;
}

/** Sans argument, oublie toutes les miniatures ; sinon, celles des vidéos disparues. */
function oublierMinis(restants) {
  for (const [id, u] of minis) if (!restants || !restants.has(id)) { URL.revokeObjectURL(u); minis.delete(id); }
}

async function dechiffrer(id, tampon) {
  const o = new Uint8Array(tampon);
  if (Video2.magie(o) === 'VSC2') {
    const { morceaux, entiere } = await Video2.relire(id, o, cle);
    if (morceaux.length < 2) throw new Error('vidéo vide');
    return Object.assign(Video2.classique(morceaux), { incomplete: !entiere });
  }
  if (new TextDecoder().decode(o.slice(0, 4)) !== 'VSC1') throw new Error('format inconnu');
  const n = o[4] << 8 | o[5];
  const secret = await crypto.subtle.decrypt({ name: 'RSA-OAEP' }, cle, o.slice(6, 6 + n));
  const aes = await crypto.subtle.importKey('raw', secret, 'AES-GCM', false, ['decrypt']);
  return crypto.subtle.decrypt({ name: 'AES-GCM', iv: o.slice(6 + n, 18 + n), additionalData: new TextEncoder().encode('VSC1' + id) }, aes, o.slice(18 + n));
}

/** Vidéo agrandie : ses commandes déborderaient de l'écran. Un appui arrête ou relance alors la lecture. */
const loupeVideo = pincer($('cadreVideo'), $('scene'), { change: (e, avant) => { if ((e.z > 1) !== avant) $('lecteur').controls = e.z === 1 && $('attenteVideo').hidden; } });
$('lecteur').addEventListener('click', () => {
  const v = $('lecteur');
  if (loupeVideo.z > 1 && loupeVideo.bouge <= 0.02) { if (v.paused) v.play().catch(() => {}); else v.pause(); }
});

/** Change à chaque ouverture et fermeture : une lecture remplacée s'arrête, même s'il s'agit de la même vidéo. */
let tourLecture = 0;
function fermerLecteur() {
  tourLecture++;
  $('lecteur').pause(); $('lecteur').removeAttribute('src'); $('visionneuse').hidden = true;
  if (urlClip) URL.revokeObjectURL(urlClip);
  urlClip = null; idLu = ''; montrerTraces(null);
  $('attenteVideo').hidden = true; $('demarrer').hidden = true; loupeVideo.entier();
}

/** Positions détectées : dessinées par-dessus la vidéo, jamais dedans. « g » : toute l'image a changé. */
const REPERES = { p: 'Personne', v: 'Véhicule', m: 'Mouvement', g: 'Toute l\'image a changé', b: 'Bruit', d: 'Demande' };
/** Si la vidéo ne porte qu'un type de véhicule, une hésitation passagère du modèle n'est pas montrée. */
function nomRepere(t) {
  const s = t.cause === 'v' ? decrire(idLu).types : [];
  return s.length === 1 ? NOMS_TYPES[s[0]] : t.cause === 'v' && NOMS_TYPES[TYPES[t.type]] || REPERES[t.cause] || 'Détection';
}
const cadres = {};
let traces = null, imageSuivante = 0;
for (const c of ['m', 'v', 'p']) {
  const d = document.createElement('div'), t = document.createElement('span');
  d.className = 'trace ' + c; d.hidden = true; d.append(t); $('reperes').append(d); cadres[c] = d;
}
const tete = document.createElement('i'); tete.id = 'tete';
const bandeau = document.createElement('p'); bandeau.hidden = true; $('reperes').append(bandeau);
const heure = ms => new Date(ms).toLocaleTimeString('fr-FR');

async function chargerTraces(id) {
  const c = clips.find(x => x.id === id);
  if (!c || !c.traces) { $('avisReperes').textContent = 'Pas de cadre : cette vidéo date d\'avant leur ajout, ou rien n\'y a été localisé.'; return; }
  try {
    const r = await appel('/api/traces/' + id);
    if (!r.ok) throw new Error();
    const j = JSON.parse(new TextDecoder().decode(await dechiffrer(id + '-traces', await r.arrayBuffer())));
    if (idLu === id) montrerTraces(j);
  } catch { if (idLu === id) $('avisReperes').textContent = 'Les cadres de cette vidéo n\'ont pas pu être lus.'; }
}

/** Regroupe les détections rapprochées d'une même cause : une par passage. */
function passages(liste) {
  const l = [], dernier = {};
  for (const t of liste) {
    const p = dernier[t.cause];
    if (p && t.ms - p.fin <= 3000) p.fin = t.ms; else l.push(dernier[t.cause] = { cause: t.cause, type: t.type, ms: t.ms, fin: t.ms });
  }
  return l;
}

function montrerTraces(j) {
  traces = j && { date: j.date, par: {}, passages: [] };
  $('avisReperes').textContent = '';
  if (j) {
    const l = j.traces.map(([ms, c, score, ...zone]) => ({ ms, cause: c === 'm' && !zone.length ? 'g' : c, score, zone: zone.slice(0, 4), type: zone[4] }));
    for (const t of l) (traces.par[t.cause] = traces.par[t.cause] || []).push(t);
    traces.passages = passages(l);
  }
  $('instants').replaceChildren(...(j ? traces.passages : []).slice(0, 40).map(p => {
    const b = document.createElement('button'), i = document.createElement('i');
    b.className = 'puce'; i.className = p.cause; b.append(i, `${nomRepere(p)} ${heure(j.date + p.ms)}`);
    // Une seconde plus tôt, pour voir arriver l'élément déclencheur.
    b.addEventListener('click', () => { $('lecteur').currentTime = Math.max(0, p.ms / 1000 - 1); $('lecteur').play().catch(() => {}); });
    return b;
  }));
  $('voirReperes').hidden = !j;
  dessinerFrise(); dessinerReperes();
}

function dessinerFrise() {
  const duree = $('lecteur').duration * 1000, connue = duree > 0 && isFinite(duree), l = traces && connue ? traces.passages : [];
  $('frise').hidden = !connue;
  $('frise').replaceChildren(...l.map(p => {
    const i = document.createElement('i');
    i.className = p.cause; i.style.left = Math.min(99, p.ms / duree * 100) + '%'; i.style.width = Math.max(1, (p.fin - p.ms) / duree * 100) + '%';
    return i;
  }), tete);
  placerTete();
}

/** Trait vertical : l'image affichée, par rapport à toute la vidéo. */
function placerTete() {
  const v = $('lecteur');
  if (v.duration > 0 && isFinite(v.duration)) tete.style.left = Math.min(100, v.currentTime / v.duration * 100) + '%';
}

/** Zone à l'instant [t]. Une personne ou un véhicule n'est cherché que de temps en temps : le cadre glisse d'une position à la suivante. */
function zoneA(liste, t, glisse) {
  let n = -1;
  while (n + 1 < liste.length && liste[n + 1].ms <= t) n++;
  if (n < 0) return null;
  const a = liste[n], b = liste[n + 1];
  if (glisse && b && b.ms - a.ms <= 3000) { const k = (t - a.ms) / (b.ms - a.ms); return { ...a, zone: a.zone.map((x, i) => x + (b.zone[i] - x) * k) }; }
  return t - a.ms <= (glisse ? 700 : 450) ? a : null;
}

function dessinerReperes() {
  placerTete();
  const v = $('lecteur'), actif = traces && v.videoWidth && $('voirReperes').getAttribute('aria-pressed') === 'true';
  // La vidéo est centrée dans le lecteur, avec des bandes noires si ses proportions diffèrent.
  const k = Math.min(v.clientWidth / v.videoWidth, v.clientHeight / v.videoHeight), l = v.videoWidth * k, h = v.videoHeight * k;
  const x0 = v.offsetLeft + (v.clientWidth - l) / 2, y0 = v.offsetTop + (v.clientHeight - h) / 2, t = v.currentTime * 1000;
  let objet = false;
  for (const c of ['p', 'v', 'm']) {
    const d = cadres[c], z = actif && traces.par[c] ? zoneA(traces.par[c], t, c !== 'm') : null;
    d.hidden = !z;
    if (!z) continue;
    const [x, y, w, e] = z.zone;
    d.style.left = x0 + x * l / 1000 + 'px'; d.style.top = y0 + y * h / 1000 + 'px'; d.style.width = w * l / 1000 + 'px'; d.style.height = e * h / 1000 + 'px';
    d.classList.toggle('dedans', y * h / 1000 < 26);
    d.classList.toggle('droite', x > 600);
    d.firstChild.textContent = c === 'm' && objet ? '' : `${nomRepere(z)}${z.score ? ` ${z.score} %` : ''}, ${heure(traces.date + z.ms)}`;
    if (c !== 'm') objet = true;
  }
  const s = actif && ['g', 'b'].filter(c => (traces.par[c] || []).some(x => x.ms <= t && t - x.ms < 1500));
  bandeau.hidden = !s || !s.length;
  if (!bandeau.hidden) { bandeau.textContent = s.map(c => REPERES[c]).join(' · '); bandeau.style.top = y0 + 8 + 'px'; }
}

function suivre() {
  dessinerReperes();
  imageSuivante = $('lecteur').paused || $('visionneuse').hidden ? 0 : requestAnimationFrame(suivre);
}
// Sans ce déplacement, le navigateur d'Android laisse un écran noir jusqu'à la lecture.
$('lecteur').addEventListener('loadedmetadata', () => { if ($('lecteur').paused && !$('lecteur').currentTime) $('lecteur').currentTime = 0.001; });
$('demarrer').addEventListener('click', () => $('lecteur').play().catch(() => { $('avisReperes').textContent = 'Ce téléphone ne peut pas lire cette vidéo.'; }));
$('lecteur').addEventListener('error', () => { if ($('lecteur').src) { $('demarrer').hidden = true; $('avisReperes').textContent = 'Ce téléphone ne peut pas lire cette vidéo.'; } });
$('lecteur').addEventListener('play', () => { $('demarrer').hidden = true; if (!imageSuivante) suivre(); });
for (const e of ['seeked', 'timeupdate', 'loadeddata', 'pause']) $('lecteur').addEventListener(e, dessinerReperes);
for (const e of ['loadedmetadata', 'durationchange']) $('lecteur').addEventListener(e, dessinerFrise);
addEventListener('resize', dessinerReperes);
document.addEventListener('fullscreenchange', () => setTimeout(dessinerReperes, 100));
$('voirReperes').addEventListener('click', () => {
  $('voirReperes').setAttribute('aria-pressed', $('voirReperes').getAttribute('aria-pressed') !== 'true'); dessinerReperes();
});
// Le plein écran du lecteur ne montrerait que la vidéo : on agrandit la vidéo et ses cadres ensemble.
if (document.fullscreenEnabled && $('cadreVideo').requestFullscreen) $('lecteur').setAttribute('controlslist', 'nodownload nofullscreen');
else $('pleinEcran').hidden = true;
$('pleinEcran').addEventListener('click', () => $('cadreVideo').requestFullscreen().catch(() => { $('avisReperes').textContent = 'Plein écran impossible.'; }));
$('sortirPlein').addEventListener('click', () => document.exitFullscreen());

const ENTIERE = 'Ce téléphone ne lit pas les vidéos au fil de l\'eau : elle doit arriver entière.';
const INTERROMPU = 'La fin manque : l\'enregistrement a été interrompu.';

/** Découpe un flux en paquets de la taille demandée ; null s'il s'arrête avant. Coupe la liaison si rien n'arrive pendant [delai]. */
function decouper(l, arret, delai, avance = () => {}) {
  let reste = new Uint8Array(0);
  return async n => {
    const recus = [reste]; let t = reste.length;
    while (t < n) {
      const garde = setTimeout(() => arret.abort(), delai);
      const { done, value } = await l.read().finally(() => clearTimeout(garde));
      if (done) return null;
      recus.push(value); t += value.length; avance(value.length);
    }
    const o = recus.length > 1 ? Video2.joindre(recus) : reste;
    reste = o.subarray(n);
    return o.subarray(0, n);
  };
}

/** Lit les octets d'une vidéo à partir de [debut], par quantités demandées. Une liaison figée est coupée. */
async function suivreOctets(id, debut, arret, avance) {
  const garde = setTimeout(() => arret.abort(), 60000);
  const r = await appel('/api/clip/' + id, undefined, debut ? { Range: `bytes=${debut}-` } : {}, { signal: arret.signal }).catch(e => { clearTimeout(garde); throw e; });
  if (!r.ok || debut && r.status !== 206) { clearTimeout(garde); arret.abort(); throw Object.assign(new Error('clip indisponible'), { definitif: true }); }
  const total = r.status === 206 ? +r.headers.get('Content-Range').split('/')[1] : +r.headers.get('Content-Length'), lire = decouper(r.body.getReader(), arret, 30000, n => avance(n, total));
  clearTimeout(garde);
  return {
    total,
    fermer: () => arret.abort(),
    lire,
  };
}

/**
 * Lit une vidéo pendant qu'elle arrive. Avancer dans la vidéo ne reçoit que la partie utile.
 * Rend la raison, en clair, si cette vidéo ou ce navigateur demande de tout recevoir d'abord ; sinon une chaîne vide. [pret] est appelé à la première image.
 */
async function lireAuFil(id, avance, pret) {
  const Source = window.MediaSource;
  if (!Source) return ENTIERE;
  const tour = tourLecture, actif = () => tour === tourLecture && ouvert, v = $('lecteur'), places = [], charges = new Set();
  let recus = 0, d = null, index = null, source = null, tampon = null, rang = 0, cible = null, arret = null, echecs = 0, entiere = false, file = Promise.resolve();
  const compter = (n, t) => { recus += n; if (!charges.has(1)) avance(recus, t); };
  const bout = appel('/api/clip/' + id, undefined, { Range: 'bytes=-16384' }).then(async r => r.ok ? new Uint8Array(await r.arrayBuffer()) : null).catch(() => null);
  /** Le lecteur n'accepte qu'une opération à la fois. */
  const ensuite = f => file = file.then(f);
  const donner = o => ensuite(() => new Promise((ok, refus) => {
    if (!actif()) return ok();
    const ko = e => refus(Object.assign(e, { definitif: true }));
    tampon.addEventListener('updateend', ok, { once: true }); tampon.addEventListener('error', () => ko(new Error('ce téléphone ne peut pas lire cette vidéo')), { once: true });
    try { tampon.appendBuffer(o); } catch (e) { ko(e); }
  }));
  const deplacer = () => {
    if (!index || !rang || !actif()) return;
    let k = 1; while (k + 1 < index.places.length && index.instants[k + 1] <= v.currentTime * 1000) k++;
    if (!charges.has(k) && k !== rang) { cible = k; if (arret) arret.abort(); }
  };
  v.addEventListener('seeking', deplacer);
  // Liaison plus lente que la vidéo : mieux vaut quelques pauses nettes qu'une image saccadée. L'avance demandée double à chaque arrêt.
  let attend = false, avanceVoulue = 2;
  const enAvance = () => { for (let i = 0; i < v.buffered.length; i++) if (v.buffered.start(i) <= v.currentTime + 0.1 && v.buffered.end(i) > v.currentTime) return v.buffered.end(i) - v.currentTime; return 0; };
  const reprendre = () => { attend = false; $('attenteVideo').hidden = true; v.play().catch(e => { if (e.name === 'NotAllowedError' && actif() && v.paused) $('demarrer').hidden = false; }); };
  const manque = async () => {
    // Un manque très court se comble seul.
    await pause(700);
    if (attend || !actif() || v.paused || v.seeking || v.readyState > 2 || charges.has(-1) || v.currentTime < 0.2) return;
    attend = true; avanceVoulue = Math.min(16, avanceVoulue * 2); v.pause();
    $('texteAttente').textContent = 'Liaison plus lente que la vidéo : la suite arrive…'; $('avanceVideo').value = 0; $('attenteVideo').hidden = false;
  };
  const verifierAvance = () => {
    if (!attend) return;
    if (!v.paused) { attend = false; $('attenteVideo').hidden = true; return; }
    $('avanceVideo').value = Math.min(100, enAvance() / avanceVoulue * 100);
    if (enAvance() >= avanceVoulue) reprendre();
  };
  v.addEventListener('waiting', manque);
  try {
    while (actif()) {
      if (cible !== null) { rang = cible; cible = null; }
      if (index) {
        while (rang < index.places.length && charges.has(rang)) rang++;
        if (rang >= index.places.length) rang = index.places.findIndex((_, i) => !charges.has(i));
        if (rang < 0) break;
      }
      arret = new AbortController();
      const avant = recus;
      let f = null;
      try {
        let ou = d ? places[rang] : 0;
        f = await suivreOctets(id, ou, arret, compter);
        if (!d) {
          const t = await f.lire(6);
          if (!t) throw Object.assign(new Error('vidéo vide'), { definitif: true });
          if (Video2.magie(t) !== 'VSC2') return 'Ancienne vidéo : elle doit arriver entière avant d\'être lue.';
          const c = await f.lire(t[4] << 8 | t[5]);
          if (!c) throw new Error('liaison coupée');
          d = await Video2.ouvrir(id, Video2.joindre([t, c]), cle).catch(() => { throw Object.assign(new Error('clip altéré'), { definitif: true }); });
          ou = places[0] = 6 + c.length;
          bout.then(b => b && Video2.lireFin(d, b)).then(j => {
            if (!j) return;
            j.places.forEach((p, i) => { places[i] = p; }); index = j; entiere = true;
            ensuite(() => { try { if (source && source.readyState === 'open') source.duration = j.duree / 1000; } catch { /* déjà plus longue */ } }).catch(() => {});
          }).catch(() => {});
        }
        while (actif() && cible === null && !charges.has(rang)) {
          if (ou + 4 > f.total) { index = index || { places: places.slice(0, rang), instants: [], duree: 0 }; break; }
          const t = await f.lire(4), n = t && (t[0] * 2 ** 24 + (t[1] << 16 | t[2] << 8 | t[3]));
          // Morceau incomplet : la vidéo s'arrête là. Sinon, c'est la liaison qui a coupé.
          if (t && ou + 4 + n > f.total) { index = index || { places: places.slice(0, rang), instants: [], duree: 0 }; break; }
          const o = t && await f.lire(n);
          if (!o) throw new Error('liaison coupée');
          const dernier = ou + 4 + n + 4 === f.total;
          const clair = await (dernier ? d.fin(rang, o) : d.morceau(rang, o)).catch(() => { throw Object.assign(new Error('clip altéré'), { definitif: true }); });
          if (dernier) { entiere = true; index = index || clair; break; }
          if (!rang) {
            const genre = Video2.type(clair);
            if (!Source.isTypeSupported(genre)) return `Ce téléphone ne lit pas ce format au fil de l'eau (${genre.split('"')[1]}) : la vidéo doit arriver entière.`;
            source = new Source(); urlClip = URL.createObjectURL(source);
            const ouverte = new Promise(ok => source.addEventListener('sourceopen', ok, { once: true }));
            v.src = urlClip; await ouverte;
            tampon = source.addSourceBuffer(genre);
            if (index) source.duration = index.duree / 1000;
          }
          await donner(clair);
          charges.add(rang); if (charges.size === 2) pret();
          verifierAvance();
          ou += 4 + n; places[++rang] = ou; echecs = 0;
        }
      } catch (e) {
        if (!actif()) return '';
        if (cible !== null) continue;
        // Trop de vidéo d'avance pour ce téléphone : elle sera reçue entière, puis lue.
        if (e.name === 'QuotaExceededError') return ENTIERE;
        if (e.definitif || v.error) throw e;
        echecs = recus > avant ? 1 : echecs + 1;
        if (echecs > 3) throw new Error('la liaison avec la caméra est trop instable. Réessayez.');
        if (!charges.has(1)) avance(recus, 0, true);
        await pause(1500);
      } finally { if (f) f.fermer(); else arret.abort(); }
    }
    if (!actif()) return '';
    if (!charges.has(1)) throw new Error('vidéo vide');
    charges.add(-1);
    await ensuite(() => { if (source.readyState === 'open') source.endOfStream(); });
    if (!entiere) $('avisReperes').textContent = INTERROMPU;
    return '';
  } finally { v.removeEventListener('seeking', deplacer); v.removeEventListener('waiting', manque); if (attend && actif()) reprendre(); }
}

/** Après la fermeture de la photo, le navigateur rend le focus à la liste : le lecteur le reprend. */
function allerAuLecteur() {
  if ($('visionneuse').hidden) return;
  $('cadreVideo').focus({ preventScroll: true });
  $('visionneuse').scrollIntoView({ block: 'start' });
}

/** Le lecteur s'ouvre tout de suite sur la miniature : le chargement peut durer, surtout à distance. */
async function lire(id, bouton) {
  bouton.disabled = true;
  fermerLecteur();
  $('lecteur').load();
  const tour = tourLecture;
  idLu = id; $('avis').textContent = '';
  if (minis.has(id)) $('lecteur').poster = minis.get(id); else $('lecteur').removeAttribute('poster');
  // Sans vidéo, les commandes du lecteur ne feraient rien : elles sont remplacées par l'avancement.
  $('lecteur').controls = false;
  $('texteAttente').textContent = 'Connexion à la caméra…'; $('avanceVideo').removeAttribute('value'); $('attenteVideo').hidden = false;
  $('visionneuse').hidden = false;
  allerAuLecteur(); requestAnimationFrame(allerAuLecteur);
  try {
    let motif = '';
    const mo = o => (o / 1e6).toFixed(1).replace('.', ',');
    const avance = (n, t, coupee) => {
      if (tour !== tourLecture) return false;
      $('texteAttente').textContent = coupee ? `Liaison coupée, reprise… ${mo(n)} Mo déjà reçus` : `${motif}Chargement : ${mo(n)} sur ${mo(t)} Mo`;
      if (t) $('avanceVideo').value = n / t * 100;
    };
    const pret = () => {
      $('attenteVideo').hidden = true; $('lecteur').controls = loupeVideo.z === 1; bouton.disabled = false;
      chargerTraces(id);
      // Après une longue attente, Android peut refuser le départ automatique.
      $('lecteur').play().catch(e => { if (e.name === 'NotAllowedError' && tour === tourLecture && $('lecteur').paused) $('demarrer').hidden = false; });
    };
    const raison = await lireAuFil(id, avance, pret);
    if (!raison || tour !== tourLecture) return;
    $('attenteVideo').hidden = false; motif = raison + ' ';
    const clair = await obtenir(id, avance);
    // Une autre vidéo a été demandée entre-temps.
    if (tour !== tourLecture) return;
    urlClip = URL.createObjectURL(new Blob([clair], { type: 'video/mp4' }));
    $('lecteur').src = urlClip;
    pret();
    if (clair.incomplete) $('avisReperes').textContent = INTERROMPU;
  } catch (e) { if (tour === tourLecture) { fermerLecteur(); $('avis').textContent = 'Lecture impossible : ' + (e.message || 'clip altéré'); } }
  finally { bouton.disabled = false; }
}

$('armer').addEventListener('click', async e => {
  const action = e.target.dataset.action;
  if (action === '/api/desarmer' && !await demander('Désactiver la surveillance ?', 'Cette caméra ne filmera plus et n\'enverra plus d\'alerte de mouvement ou de bruit, pour tous les téléphones, jusqu\'à ce qu\'elle soit réactivée.', 'Désactiver', 'danger')) return;
  commander(action);
});
for (const n of ['avant', 'apres']) $(n).addEventListener('change', async () => {
  const r = await appel('/api/durees', $('avant').value + ',' + $('apres').value);
  if (r.ok) montrerEtat(await r.json()); else $('message').textContent = 'Durée non enregistrée.';
});
$('vision').addEventListener('change', async () => {
  const r = await appel('/api/vision', $('vision').value);
  if (r.ok) montrerEtat(await r.json()); else $('message').textContent = 'Sensibilité non enregistrée.';
});
$('garder').addEventListener('change', async () => {
  const r = await appel('/api/tri', $('garder').value);
  if (r.ok) montrerEtat(await r.json()); else $('message').textContent = 'Choix des mouvements non enregistré.';
});
/** Une ligne par caméra utilisée. Une caméra coupée n'a pas encore dit ce que son objectif permet. */
const AIDES_NETTETE = { fixe: 'Objectif fixe : il n’y a rien à régler.', impossible: 'Ce téléphone ne permet pas de bloquer la mise au point.', ignoree: 'Le téléphone n’a pas appliqué cette distance : la mise au point peut encore bouger.' };
function montrerNettete(s) {
  const vues = s.cameras.filter(c => c.nettete);
  $('carteNettete').hidden = !vues.length;
  for (const l of [...$('nettetes').children]) if (!vues.some(c => c.face === l.dataset.face)) l.remove();
  for (const c of vues) {
    let l = [...$('nettetes').children].find(x => x.dataset.face === c.face);
    if (!l) {
      l = document.createElement('div'); l.dataset.face = c.face;
      const d = document.createElement('div'), t = document.createElement('label'), m = document.createElement('select'), a = document.createElement('p');
      d.className = 'choix'; a.className = 'aide'; m.id = 'nettete-' + c.face; a.id = 'aideNettete-' + c.face; t.htmlFor = m.id; t.textContent = NOMS[c.face];
      m.setAttribute('aria-describedby', a.id);
      m.append(new Option('Automatique', 'auto'), new Option('Bloquée au loin', 'loin'), new Option('Bloquée à 10 m environ', '10m'), new Option('Bloquée à 5 m environ', '5m'), new Option('Bloquée à 2 m environ', '2m'));
      m.addEventListener('change', async () => {
        const r = await appel('/api/nettete/' + c.face, m.value);
        if (r.ok) montrerEtat(await r.json()); else $('message').textContent = 'Mise au point non enregistrée.';
      });
      d.append(t, m); l.append(d, a); $('nettetes').append(l);
    }
    const m = l.querySelector('select'), a = l.querySelector('p');
    m.disabled = c.objectif === 'fixe' || c.objectif === 'impossible';
    if (document.activeElement !== m) m.value = m.disabled ? 'auto' : c.nettete;
    a.textContent = AIDES_NETTETE[c.objectif] || ''; a.hidden = !a.textContent;
  }
}
/** Places possibles sur ce téléphone, et celle en cours même si elle n'est plus proposée. */
let places = '';
function montrerPlace(k) {
  const s = $('place'), actuel = k.octetsMax / 1e9, choix = [1, 2, 5, 10, 20, 30, 50, 100, 200].filter(g => g === actuel || g * 1e9 <= k.possibles);
  if (document.activeElement === s) return;
  const cle = `${actuel}/${choix}`;
  if (cle !== places) {
    places = cle;
    const l = choix.map(g => new Option(`${g} Go`, g));
    if (!choix.includes(actuel)) l.push(new Option(`${taille(k.octetsMax)} (automatique)`, ''));
    s.replaceChildren(...l);
  }
  s.value = choix.includes(actuel) ? actuel : '';
  s.dataset.octets = k.octets;
  $('aidePlace').textContent = `10 Go contiennent environ 9 heures de vidéo. Ce téléphone peut en réserver ${taille(k.possibles)}. Une fois l'espace rempli, les vidéos les moins utiles s'effacent. Elles s'effacent aussi après ${k.jours} jours. Les archives sont comptées à part.`;
}
$('place').addEventListener('change', async () => {
  const s = $('place'), go = +s.value, trop = s.dataset.octets - go * 1e9;
  s.blur();
  if (!go || trop > 0 && !await demander(`Réduire à ${go} Go ?`, `Environ ${taille(trop)} de vidéos seront effacés définitivement : d'abord celles sans personne ni véhicule, puis les plus anciennes. Les archives restent.`, 'Réduire et effacer', 'danger')) { await rafraichir(); return; }
  const r = await appel('/api/place', String(go));
  if (r.ok) montrerEtat(await r.json()); else { $('message').textContent = 'Espace non modifié : place insuffisante sur le téléphone.'; await rafraichir(); }
});
async function rafraichir() { const r = await appel('/api/etat'); if (r.ok) montrerEtat(await r.json()); }

$('coin').addEventListener('change', async () => {
  const r = await appel('/api/coin', $('coin').value);
  if (r.ok) montrerEtat(await r.json()); else $('message').textContent = 'Emplacement non enregistré.';
});
$('micro').addEventListener('change', async () => {
  const d = $('detecterSon').checked ? $('sensibilite').value : 'coupe';
  const r = await appel('/api/micro', d + ',' + ($('sonVideo').checked ? 1 : 0));
  if (r.ok) montrerEtat(await r.json()); else $('message').textContent = 'Réglage du micro non enregistré.';
});
$('capteurs').addEventListener('change', async () => {
  const r = await appel('/api/capteurs', [...document.querySelectorAll('#capteurs input:checked')].map(c => c.value).join(','));
  if (r.ok) montrerEtat(await r.json()); else $('message').textContent = 'Choix non enregistré.';
});
$('enregistrer').addEventListener('click', async () => { await appel('/api/enregistrer', ''); });
$('sortir').addEventListener('click', async () => {
  if (!await demander('Se déconnecter ?', 'La phrase secrète sera redemandée sur ce téléphone.', 'Se déconnecter', '')) return;
  try {
    const r = await appel('/api/deconnexion', '');
    if (!r.ok && r.status !== 401) throw new Error();
    await oublierCle(); fermer('Vous êtes déconnecté.');
  } catch { $('message').textContent = 'La caméra ne répond pas : vous êtes toujours connecté.'; }
});

// Dans l'application Alertes, ces deux éléments sont inutiles : elle est installée et n'ouvre pas de fichier.
if (window.Telechargement) { $('obtenir').hidden = true; $('maj').hidden = true; }
if (window.Telechargement && window.Telechargement.version) {
  const actuelle = window.Telechargement.version();
  $('monApplication').hidden = false; $('versionAlertes').textContent = actuelle;
  $('ouvrirAccueil').addEventListener('click', () => window.Telechargement.accueil());
  fetch('/api/version').then(r => r.json()).then(v => {
    const nouvelle = v.nom !== actuelle;
    $('majAlertes').textContent = nouvelle ? `La version ${v.nom} est disponible.` : 'Alertes est à jour.';
    $('ouvrirAccueil').hidden = !nouvelle;
  }).catch(() => {});
}
// Une application qui affiche cette page (« wv ») ne sait pas télécharger : c'est le cas d'Alertes 0.1.
const dansUneApplication = /; wv\)/.test(navigator.userAgent);
$('telechargerAlertes').addEventListener('click', async () => {
  const s = $('suiviAlertes');
  if (coffreAndroid) { s.textContent = 'Alertes est déjà installée ici. Ses mises à jour se font depuis son écran d\'accueil.'; return; }
  if (dansUneApplication) { s.textContent = `Impossible depuis cette application. Ouvrez ${location.origin} dans un navigateur (Chrome, Firefox…), puis touchez de nouveau ce bouton.`; return; }
  $('telechargerAlertes').disabled = true;
  s.textContent = 'Téléchargement…';
  try {
    // Passe par la page : le gestionnaire de téléchargements refuserait le certificat de la caméra.
    const v = await (await fetch('/api/version')).json(), r = await fetch('/alertes.apk');
    if (!r.ok) throw new Error('fichier indisponible');
    const octets = await r.arrayBuffer();
    if (window.crypto && crypto.subtle && hex(await crypto.subtle.digest('SHA-256', octets)) !== v.sha256) throw new Error('fichier altéré');
    const a = document.createElement('a'), u = URL.createObjectURL(new Blob([octets], { type: 'application/vnd.android.package-archive' }));
    a.href = u; a.download = `sentinelle-alertes-${v.nom}.apk`; document.body.append(a); a.click(); a.remove();
    setTimeout(() => URL.revokeObjectURL(u), 60000);
    s.textContent = `Fichier ${a.download} téléchargé. Ouvrez-le depuis la notification ou le dossier Téléchargements, puis acceptez l'installation par-dessus l'ancienne version.`;
  } catch (e) { s.textContent = 'Téléchargement impossible : ' + e.message; }
  finally { $('telechargerAlertes').disabled = false; }
});
$('paquet').addEventListener('change', () => { $('installer').disabled = !$('paquet').files.length; });
$('installer').addEventListener('click', async () => {
  const f = $('paquet').files[0];
  if (!f || !await demander('Mettre à jour la caméra ?', 'La surveillance s\'interrompt quelques instants. Les vidéos et les réglages sont conservés.', 'Mettre à jour', '')) return;
  $('installer').disabled = true;
  $('suivi').textContent = 'Envoi…';
  try {
    if (f.size > 30e6) throw new Error('fichier trop gros');
    const r = await appel('/api/maj', f);
    if (!r.ok) throw new Error(await r.text());
    $('suivi').textContent = 'Installation lancée. Rechargez cette page dans une minute et vérifiez la version. Si elle n\'a pas changé, une confirmation attend sur l\'écran de la caméra.';
  } catch (e) { $('suivi').textContent = 'Mise à jour impossible : ' + e.message; }
  finally { $('installer').disabled = false; }
});

for (const b of document.querySelectorAll('[data-message]')) b.addEventListener('click', async () => {
  if (!await demander('Diffuser dans la maison ?', b.textContent + ', au volume maximal.', 'Diffuser', '')) return;
  try {
    const r = await appel('/api/message', b.dataset.message);
    $('voix').textContent = r.ok ? 'Message diffusé.' : 'Message non diffusé. Vérifiez que la synthèse vocale en français est installée sur le téléphone qui filme.';
  } catch { $('voix').textContent = 'Caméra injoignable : message non diffusé.'; }
});

let direct = null;
function arreterVoix(texte) {
  const d = direct;
  direct = null;
  if (d) { clearTimeout(d.fin); d.flux.getTracks().forEach(p => p.stop()); d.contexte.close(); }
  $('parler').textContent = 'Parler en direct'; $('parler').setAttribute('aria-pressed', 'false');
  $('voix').textContent = texte;
}

$('parler').addEventListener('click', async () => {
  if (direct) { arreterVoix('Micro coupé.'); return; }
  // Le son de la caméra repartirait vers elle par ce micro.
  ecouterDirect(null, false);
  if (!navigator.mediaDevices) { $('voix').textContent = 'Ce navigateur ne donne pas accès au micro.'; return; }
  $('parler').disabled = true;
  let flux = null;
  try {
    flux = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true } });
    if (document.hidden) throw new Error('page quittée');
    const contexte = new AudioContext(), source = contexte.createMediaStreamSource(flux), noeud = contexte.createScriptProcessor(4096, 1, 1);
    const d = direct = { flux, contexte, attente: 0, suite: Promise.resolve() };
    const pas = contexte.sampleRate / 16000;
    let reste = 0, tampon = [];
    noeud.onaudioprocess = e => {
      if (direct !== d) return;
      const x = e.inputBuffer.getChannelData(0);
      let k = reste;
      for (; k < x.length; k += pas) {
        // Moyenne des échantillons couverts : évite les sifflements du passage à 16 kHz.
        const a = Math.floor(k), z = Math.min(x.length, Math.max(a + 1, Math.floor(k + pas)));
        let s = 0; for (let i = a; i < z; i++) s += x[i];
        tampon.push(Math.max(-1, Math.min(1, s / (z - a))) * 32767);
      }
      reste = k - x.length;
      if (tampon.length < 3200) return;
      const bloc = Int16Array.from(tampon); tampon = [];
      // Liaison trop lente : on saute un morceau plutôt que de prendre du retard.
      if (d.attente > 6) return;
      d.attente++;
      d.suite = d.suite.then(() => appel('/api/parler', bloc.buffer)).then(r => { if (!r.ok) throw new Error(); })
        .catch(() => { if (direct === d) arreterVoix('Liaison interrompue : votre voix ne passe plus.'); }).finally(() => { d.attente--; });
    };
    source.connect(noeud); noeud.connect(contexte.destination);
    d.fin = setTimeout(() => arreterVoix('Micro coupé après deux minutes.'), 120000);
    $('parler').textContent = 'Arrêter de parler'; $('parler').setAttribute('aria-pressed', 'true');
    $('voix').textContent = 'Parlez : on vous entend sur place.';
  } catch (e) { flux?.getTracks().forEach(p => p.stop()); arreterVoix(e.name === 'NotAllowedError' ? 'Micro refusé : autorisez-le pour parler.' : 'Micro indisponible.'); }
  finally { $('parler').disabled = false; }
});
document.addEventListener('visibilitychange', () => { if (document.hidden && direct) arreterVoix('Micro coupé.'); if (document.hidden) for (const f of $('vues').children) arreterDirect(f); });
reprendre();
