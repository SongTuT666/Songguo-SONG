/* SONG — retain only the two raw lyric palettes for the audible handoff.
 * No image references, extra requests or sampling in the frame loop. */
(function (root) {
  'use strict';
  var outgoing = null, incoming = null;

  function reset() { outgoing = incoming = null; }
  function begin(from, to) {
    reset();
    if (!from || !to || from === to || typeof stageLyrics === 'undefined') return;
    // The normal cover callback will replace coverPalette at the title switch.
    // Keep A's target palette, not a transient colour from the single-line tween.
    outgoing = { key: from, palette: stageLyrics.coverPalette };
    incoming = { key: to, palette: null };
  }
  function prepare(key, canvas) {
    if (!incoming || incoming.key !== key || !canvas) return;
    // Extract-only uses the same artwork sampling, luminance and monochrome
    // rules as the original renderer, but cannot recolour the current line.
    incoming.palette = updateLyricPaletteFromCover(canvas, true) || null;
    incoming.effective = null;
  }
  function committed(key) {
    // A normal, non-preview B commit already sampled the artwork.
    if (!incoming || incoming.key !== key || stageLyrics.coverPalette === outgoing.palette) return;
    incoming.palette = stageLyrics.coverPalette;
    incoming.effective = null;
  }
  function get(key) {
    if (!outgoing || fx.lyricColorMode === 'custom') return null;
    var lane = outgoing.key === key ? outgoing : incoming.key === key ? incoming : null;
    if (!lane || !lane.palette) return null;
    // Keep the identity stable for the mesh until an actual setting changes.
    if (!lane.effective || lane.mode !== fx.lyricHighlightMode || lane.highlight !== fx.lyricHighlightColor ||
        lane.linked !== fx.lyricGlowLinked || lane.glow !== fx.lyricGlowColor) {
      lane.mode = fx.lyricHighlightMode;
      lane.highlight = fx.lyricHighlightColor;
      lane.linked = fx.lyricGlowLinked;
      lane.glow = fx.lyricGlowColor;
      lane.effective = effectiveLyricPalette(lane.palette);
    }
    return lane.effective;
  }
  root.SongDuetPalette = { begin: begin, prepare: prepare, committed: committed, get: get, reset: reset };
})(window);
