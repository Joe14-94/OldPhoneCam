'use strict';
/** Vidéos écrites au fil de l'eau (VSC2) : déchiffrement morceau par morceau, et mise en forme des copies. Rien ici ne touche à la page. */
const Video2 = (() => {
  const vue = o => new DataView(o.buffer, o.byteOffset, o.byteLength), texte = t => new TextEncoder().encode(t);
  const i32 = v => { const o = new Uint8Array(4); new DataView(o.buffer).setUint32(0, v); return o; };
  const joindre = l => { const o = new Uint8Array(l.reduce((s, x) => s + x.length, 0)); let p = 0; for (const x of l) { o.set(x, p); p += x.length; } return o; };
  const magie = o => String.fromCharCode(...o.subarray(0, 4));

  /** [tete] : les 6 premiers octets et la clé chiffrée. Chaque morceau est lié à son rang et à sa vidéo. */
  async function ouvrir(id, tete, cle) {
    const secret = await crypto.subtle.decrypt({ name: 'RSA-OAEP' }, cle, tete.subarray(6));
    const aes = await crypto.subtle.importKey('raw', secret, 'AES-GCM', false, ['decrypt']), souche = id.split('-').slice(0, 4).join('-');
    const lire = async (rang, contexte, o) => {
      const iv = new Uint8Array(12); new DataView(iv.buffer).setUint32(8, rang);
      return new Uint8Array(await crypto.subtle.decrypt({ name: 'AES-GCM', iv, additionalData: texte('VSC2' + contexte) }, aes, o));
    };
    return {
      morceau: (rang, o) => lire(rang, `${souche}/${rang}`, o),
      /** Index placé à la fin. Il n'existe que si la vidéo est complète. */
      fin: async (rang, o) => JSON.parse(new TextDecoder().decode(await lire(rang, `${id}/fin/${rang}`, o))),
    };
  }

  /** Dernier morceau, à partir des derniers octets du fichier ; null si la vidéo a été interrompue. Le rang se déduit de l'index lui-même : il est essayé. */
  async function lireFin(d, bout) {
    if (bout.length < 8) return null;
    const v = vue(bout), t = v.getUint32(bout.length - 4), a = bout.length - 4 - t;
    if (t < 16 || a < 4 || v.getUint32(a - 4) !== t) return null;
    // Une vidéo compte au plus quelques centaines de morceaux d'une seconde.
    for (let i = 0; i < 1000; i += 25) {
      const r = await Promise.all(Array.from({ length: 25 }, (_, k) => d.fin(i + k, bout.subarray(a, a + t)).catch(() => null)));
      const j = r.find((x, k) => x && x.places.length === i + k);
      if (j) return j;
    }
    return null;
  }

  /** Fichier entier déjà reçu. Rend les morceaux en clair, et dit si la fin est là. */
  async function relire(id, o, cle) {
    const v = vue(o), n = 6 + v.getUint16(4), d = await ouvrir(id, o.subarray(0, n), cle), l = [];
    for (let p = n; p + 4 <= o.length;) {
      const t = v.getUint32(p), f = p + 4 + t;
      if (f > o.length) break;
      const m = o.subarray(p + 4, f);
      if (f + 4 === o.length && v.getUint32(f) === t) { await d.fin(l.length, m); return { morceaux: l, entiere: true }; }
      l.push(await d.morceau(l.length, m)); p = f;
    }
    return { morceaux: l, entiere: false };
  }

  function* boites(o, a = 0, b = o.length) {
    for (let p = a; p + 8 <= b;) { const t = vue(o).getUint32(p); if (t < 8) return; yield { nom: magie(o.subarray(p + 4)), a: p + 8, b: p + t, p }; p += t; }
  }
  const boite = (nom, ...l) => { const c = joindre(l); return joindre([i32(8 + c.length), texte(nom), c]); };
  const CONTENEURS = ['moov', 'trak', 'mdia', 'minf', 'stbl', 'moof', 'traf'];
  function chercher(o, nom, a = 0, b = o.length) {
    for (const x of boites(o, a, b)) { if (x.nom === nom) return x; if (CONTENEURS.includes(x.nom)) { const r = chercher(o, nom, x.a, x.b); if (r) return r; } }
    return null;
  }

  /** Type à annoncer au lecteur du navigateur. */
  function type(entete) {
    let c = '';
    for (let i = 0; i + 8 < entete.length; i++) if (magie(entete.subarray(i)) === 'avcC') { c = [5, 6, 7].map(k => entete[i + k].toString(16).padStart(2, '0')).join(''); break; }
    return `video/mp4; codecs="avc1.${c}${chercher(entete, 'smhd') ? ', mp4a.40.2' : ''}"`;
  }

  /** MP4 habituel, que toutes les galeries et messageries savent lire, à partir des fragments. */
  function classique(morceaux) {
    const [entete, ...fragments] = morceaux, pistes = new Map(), corps = [];
    const ftyp = boite('ftyp', texte('isom'), i32(512), texte('isomiso2avc1mp41')), debut = ftyp.length + 8;
    let place = debut;
    for (const f of fragments) {
      const v = vue(f);
      const moof = chercher(f, 'moof'), mdat = chercher(f, 'mdat');
      for (const t of boites(f, moof.a, moof.b)) if (t.nom === 'traf') {
        const h = chercher(f, 'tfhd', t.a, t.b), d = chercher(f, 'tfdt', t.a, t.b), r = chercher(f, 'trun', t.a, t.b), id = v.getUint32(h.a + 4);
        const p = pistes.get(id) || { temps: [], tailles: [], cles: [], places: [], nombres: [], fin: 0 }; pistes.set(id, p);
        let quand = v.getUint32(d.a + 4) * 2 ** 32 + v.getUint32(d.a + 8);
        const n = v.getUint32(r.a + 4);
        p.places.push(place + v.getInt32(r.a + 8) - mdat.a); p.nombres.push(n);
        for (let i = 0, a = r.a + 12; i < n; i++, a += 12) { p.temps.push(quand); quand += v.getUint32(a); p.tailles.push(v.getUint32(a + 4)); if (v.getUint32(a + 8) === 0x02000000) p.cles.push(p.temps.length); }
        p.fin = quand;
      }
      const o = f.subarray(mdat.a, mdat.b); corps.push(o); place += o.length;
    }
    const table = (nom, l, large = 1) => boite(nom, i32(0), i32(l.length / large), ...l.map(i32));
    /** Regroupe les valeurs égales qui se suivent. */
    const suites = l => { const r = []; for (const x of l) if (r.length && r[r.length - 1] === x) r[r.length - 2]++; else r.push(1, x); return r; };
    let longue = 0;
    const refaire = (x, p, horloge) => {
      const o = entete, ms = p ? Math.round(p.fin * 1000 / horloge) : 0;
      if (CONTENEURS.includes(x.nom)) return boite(x.nom, ...[...boites(o, x.a, x.b)].map(y => refaire(y, p, horloge)));
      const c = o.slice(x.a, x.b);
      if (x.nom === 'tkhd') vue(c).setUint32(20, ms);
      if (x.nom === 'mdhd') vue(c).setUint32(16, p.fin);
      if (x.nom === 'stts') { const t = [...p.temps, p.fin]; t[0] = 0; return table('stts', suites(t.slice(1).map((y, i) => y - t[i])), 2); }
      if (x.nom === 'stsc') { const l = []; p.nombres.forEach((n, i) => { if (!i || n !== p.nombres[i - 1]) l.push(i + 1, n, 1); }); return table('stsc', l, 3); }
      if (x.nom === 'stsz') return boite('stsz', i32(0), i32(0), i32(p.tailles.length), ...p.tailles.map(i32));
      if (x.nom === 'stco') return joindre([table('stco', p.places), p.cles.length < p.temps.length ? table('stss', p.cles) : new Uint8Array(0)]);
      return boite(x.nom, c);
    };
    const moov = [], m = chercher(entete, 'moov');
    for (const x of boites(entete, m.a, m.b)) {
      if (x.nom === 'mvex') continue;
      if (x.nom !== 'trak') { moov.push(x); continue; }
      const h = chercher(entete, 'tkhd', x.a, x.b), d = chercher(entete, 'mdhd', x.a, x.b), p = pistes.get(vue(entete).getUint32(h.a + 12)), horloge = vue(entete).getUint32(d.a + 12);
      if (!p) continue;
      longue = Math.max(longue, Math.round(p.fin * 1000 / horloge)); moov.push(refaire(x, p, horloge));
    }
    const pieces = moov.map(x => { if (x instanceof Uint8Array) return x; const c = entete.slice(x.a, x.b); if (x.nom === 'mvhd') vue(c).setUint32(16, longue); return boite(x.nom, c); });
    return joindre([ftyp, i32(8 + place - debut), texte('mdat'), ...corps, boite('moov', ...pieces)]);
  }

  return { ouvrir, lireFin, relire, type, classique, joindre, magie };
})();
if (typeof module !== 'undefined') module.exports = Video2;
