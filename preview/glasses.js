// The app's layout code from core/ (G1Text, CaptionScreen, Sentences), in JavaScript.
// check.mjs compares it with the Kotlin original, so change both together.
const G1 = (() => {
  const WIDTH = 488, LINES = 5;
  const widths = new Map();
  const put = (w, s) => { for (const c of s) widths.set(c, w); };
  put(1, "!',.:;il|");
  put(2, ' "()I[]`jÍí');
  put(3, '*/1J\\_rt{}ÎÏîï');
  put(4, '+-<=>EFL^bcdefghknopqsz' + 'ÈÉÊËçèéêëôößñó');
  put(5, '$023456789?BCDGHKNOPQRSTUZauvxy' + 'ÇÔÙÛÜàùûüÿäÖâáÑúÓÚ');
  put(6, '#%AVXYÀÂŸÄÁ');
  put(7, '&@MWmw~');
  put(1, 'ı');
  put(2, 'ĳÌì');
  put(3, 'łřťț');
  put(4, 'ĲšžòõþćčĘęĚěğńňśşźżșő');
  put(5, 'ẞŠŽÐÒÕÞãåðøýąĆČĎĞŁŃŇŘŚŞŤŮůŹŻăȘȚŐŰű');
  put(6, 'ÃÅØÝĄďĂ');
  put(8, 'Ææ');
  put(1, 'і');
  put(2, 'Іїј');
  put(3, 'Ї');
  put(4, 'ГЃЈгѓґкќпџ');
  put(5, 'ҐЕЁКЌПРЅабвеёзийлнорстхчцьѕєэћяђ');
  put(6, 'БВЗИЙЛНОСТУЎХЧЦЏЬЄЭЯджмуўфшщыъю');
  put(7, 'АДЫЋ');
  put(8, 'ЖМФШЪЮЂњ');
  put(9, 'Щљ');
  put(10, 'Њ');
  put(12, 'Љ');
  const swap = { '‘': "'", '’': "'", '“': '"', '”': '"', '„': '"', '–': '-', '—': '-', '…': '...', '\u00a0': ' ', '€': 'EUR ', 'đ': 'd', 'Đ': 'Ð', 'ħ': 'h', 'Ħ': 'H', 'œ': 'oe', 'Œ': 'OE' };

  const advance = c => ((widths.get(c) ?? 6) + 1) * 2;
  const width = s => [...s].reduce((sum, c) => sum + advance(c), 0);
  const sanitize = text => [...text.normalize('NFC')].map(c =>
    swap[c] ?? (widths.has(c) ? c : /\s/.test(c) ? ' ' : [...c.normalize('NFD')].filter(x => widths.has(x)).join(''))
  ).join('').replace(/ +/g, ' ').trim();

  function wrap(text) {
    const out = [];
    let line = '';
    for (const word of sanitize(text).split(' ').filter(Boolean)) {
      const joined = line ? line + ' ' + word : word;
      if (width(joined) <= WIDTH) { line = joined; continue; }
      if (line) out.push(line);
      line = word;
      while (width(line) > WIDTH) {
        let fits = line.length;
        while (fits > 1 && width(line.slice(0, fits)) > WIDTH) fits--;
        out.push(line.slice(0, fits));
        line = line.slice(fits);
      }
    }
    if (line) out.push(line);
    return out;
  }

  /** captions: [{id, english, final}], oldest first. */
  class Screen {
    captions = [];
    update(c) {
      const at = this.captions.findIndex(x => x.id === c.id);
      if (!c.english.trim()) { if (at >= 0) this.captions.splice(at, 1); }
      else if (at >= 0) { if (!this.captions[at].final || c.final) this.captions[at] = c; }
      else this.captions.push(c);
      while (this.captions.length > LINES) this.captions.shift();
    }
    clear() { this.captions = []; }
    render(lines) { return this.captions.flatMap(c => wrap(c.english)).slice(-lines); }
  }

  const abbreviations = new Set('dhr. mevr. mw. dr. drs. ir. ing. mr. prof. st. nr. bijv. bv. enz. o.a. d.w.z. m.b.t. t/m. ca. blz. tel. jl. fr. hr. hrn. z.b. bzw. mrs. ms. sr. sra. sig. sig.ra t.ex. f.eks. bl.a. np. tzv. т.е.'.split(' '));
  function sentences(text) {
    const out = [], words = text.trim().split(/\s+/).filter(Boolean);
    let current = [];
    words.forEach((w, i) => {
      current.push(w);
      const next = words[i + 1];
      if ('.?!'.includes(w.at(-1)) && !abbreviations.has(w.toLowerCase()) && (!next || !/^\p{Ll}/u.test(next))) {
        out.push(current.join(' '));
        current = [];
      }
    });
    if (current.length) out.push(current.join(' '));
    return out;
  }
  return { WIDTH, LINES, advance, width, sanitize, wrap, Screen, sentences };
})();
if (typeof module !== 'undefined') module.exports = G1;
