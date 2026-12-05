package com.drtechn.drgemini.webview;

public final class SpoofScripts {

    private SpoofScripts() {
    }

    public static final String VISIBILITY_SPOOF_AND_RAF_KEEPALIVE_JS =
            "(function() {" +
            "  'use strict';" +
            "  if (window.__drGeminiSpoofInstalled) return;" +
            "  window.__drGeminiSpoofInstalled = true;" +
            "  if (typeof window.__drGeminiSpoofEnabled === 'undefined') {" +
            "    window.__drGeminiSpoofEnabled = true;" +
            "  }" +

            "  var defineProp = function(target, prop, getter) {" +
            "    try {" +
            "      Object.defineProperty(target, prop, {" +
            "        get: getter," +
            "        configurable: true," +
            "        enumerable: true" +
            "      });" +
            "    } catch (e) {}" +
            "  };" +

            "  var origVisDesc = Object.getOwnPropertyDescriptor(Document.prototype, 'visibilityState');" +
            "  var origHiddenDesc = Object.getOwnPropertyDescriptor(Document.prototype, 'hidden');" +
            "  var origHasFocus = Document.prototype.hasFocus;" +

            "  defineProp(Document.prototype, 'visibilityState', function() {" +
            "    if (window.__drGeminiSpoofEnabled) return 'visible';" +
            "    return origVisDesc && origVisDesc.get ? origVisDesc.get.call(this) : 'visible';" +
            "  });" +
            "  defineProp(Document.prototype, 'hidden', function() {" +
            "    if (window.__drGeminiSpoofEnabled) return false;" +
            "    return origHiddenDesc && origHiddenDesc.get ? origHiddenDesc.get.call(this) : false;" +
            "  });" +
            "  defineProp(Document.prototype, 'webkitVisibilityState', function() {" +
            "    return window.__drGeminiSpoofEnabled ? 'visible' : document.visibilityState;" +
            "  });" +
            "  defineProp(Document.prototype, 'webkitHidden', function() {" +
            "    return window.__drGeminiSpoofEnabled ? false : document.hidden;" +
            "  });" +

            "  Document.prototype.hasFocus = function() {" +
            "    if (window.__drGeminiSpoofEnabled) return true;" +
            "    return origHasFocus ? origHasFocus.call(this) : true;" +
            "  };" +

            "  var blockedEvents = ['visibilitychange', 'webkitvisibilitychange', 'freeze', 'pagehide'];" +
            "  var swallowIfEnabled = function(ev) {" +
            "    if (window.__drGeminiSpoofEnabled) {" +
            "      ev.stopImmediatePropagation();" +
            "    }" +
            "  };" +
            "  blockedEvents.forEach(function(evtName) {" +
            "    try {" +
            "      window.addEventListener(evtName, swallowIfEnabled, true);" +
            "      document.addEventListener(evtName, swallowIfEnabled, true);" +
            "    } catch (e) {}" +
            "  });" +

            "  var releaseLockFn = null;" +
            "  var lockActive = false;" +
            "  var ensureWebLock = function() {" +
            "    if (!window.__drGeminiSpoofEnabled || lockActive) return;" +
            "    if (!navigator.locks || typeof navigator.locks.request !== 'function') return;" +
            "    lockActive = true;" +
            "    var cleanup = function() { lockActive = false; releaseLockFn = null; };" +
            "    try {" +
            "      navigator.locks.request('drgemini_keepalive_lock', { mode: 'exclusive' }, function() {" +
            "        return new Promise(function(resolve) { releaseLockFn = resolve; });" +
            "      }).then(cleanup, cleanup);" +
            "    } catch (e) {" +
            "      cleanup();" +
            "    }" +
            "  };" +
            "  var releaseWebLock = function() {" +
            "    if (releaseLockFn) {" +
            "      var fn = releaseLockFn;" +
            "      releaseLockFn = null;" +
            "      lockActive = false;" +
            "      try { fn(); } catch (e) {}" +
            "    }" +
            "  };" +
            "  ensureWebLock();" +

            "  var activeFrames = new Map();" +
            "  var origRAF = window.requestAnimationFrame ? window.requestAnimationFrame.bind(window) : null;" +
            "  var origCancelRAF = window.cancelAnimationFrame ? window.cancelAnimationFrame.bind(window) : null;" +
            "  if (origRAF && origCancelRAF) {" +
            "    var nextVirtualId = 1;" +
            "    window.requestAnimationFrame = function(callback) {" +
            "      if (!window.__drGeminiSpoofEnabled) {" +
            "        return origRAF(callback);" +
            "      }" +
            "      var vId = nextVirtualId++;" +
            "      var entry = { done: false, nativeId: 0, timerId: 0, run: null };" +
            "      var runOnce = function(ts) {" +
            "        if (entry.done) return;" +
            "        entry.done = true;" +
            "        activeFrames.delete(vId);" +
            "        if (entry.timerId) clearTimeout(entry.timerId);" +
            "        if (entry.nativeId) origCancelRAF(entry.nativeId);" +
            "        try { callback(typeof ts === 'number' ? ts : performance.now()); } catch (err) { console.error(err); }" +
            "      };" +
            "      entry.run = runOnce;" +
            "      activeFrames.set(vId, entry);" +
            "      entry.nativeId = origRAF(function(ts) { runOnce(ts); });" +
            "      entry.timerId = setTimeout(function() { runOnce(performance.now()); }, 100);" +
            "      return vId;" +
            "    };" +
            "    window.cancelAnimationFrame = function(vId) {" +
            "      var entry = activeFrames.get(vId);" +
            "      if (entry) {" +
            "        entry.done = true;" +
            "        activeFrames.delete(vId);" +
            "        if (entry.timerId) clearTimeout(entry.timerId);" +
            "        if (entry.nativeId) origCancelRAF(entry.nativeId);" +
            "      } else {" +
            "        origCancelRAF(vId);" +
            "      }" +
            "    };" +
            "  }" +

            "  window.__drGeminiSetSpoof = function(enabled) {" +
            "    window.__drGeminiSpoofEnabled = !!enabled;" +
            "    if (window.__drGeminiSpoofEnabled) { ensureWebLock(); } else { releaseWebLock(); }" +
            "  };" +

            "  window.__drGeminiNativeTick = function() {" +
            "    if (!window.__drGeminiSpoofEnabled) return;" +
            "    ensureWebLock();" +
            "    if (activeFrames.size > 0) {" +
            "      var now = performance.now();" +
            "      var pending = Array.from(activeFrames.values());" +
            "      for (var i = 0; i < pending.length; i++) {" +
            "        if (pending[i] && !pending[i].done && pending[i].run) {" +
            "          pending[i].run(now);" +
            "        }" +
            "      }" +
            "    }" +
            "  };" +
            "})();";

    public static String setSpoofToggleJs(boolean enabled) {
        return "if (window.__drGeminiSetSpoof) { window.__drGeminiSetSpoof(" + enabled + "); } "
                + "else { window.__drGeminiSpoofEnabled = " + enabled + "; }";
    }

    public static String buildInsertTextJs(String text) {
        String safe = escapeJs(text);
        return "(function() {" +
                "  try {" +
                "    var el = document.querySelector('rich-textarea [contenteditable=\"true\"], div[contenteditable=\"true\"][role=\"textbox\"], textarea');" +
                "    if (!el) return false;" +
                "    el.focus();" +
                "    if (el.tagName === 'TEXTAREA') {" +
                "      el.value = (el.value ? el.value + '\\n' : '') + '" + safe + "';" +
                "      el.dispatchEvent(new Event('input', { bubbles: true }));" +
                "      return true;" +
                "    }" +
                "    document.execCommand('insertText', false, '" + safe + "');" +
                "    return true;" +
                "  } catch (e) { return false; }" +
                "})();";
    }

    public static String buildBlobDownloadJs(String blobUrl, String fileName, String mimeType) {
        String safeUrl = escapeJs(blobUrl);
        String safeName = escapeJs(fileName);
        String safeMime = escapeJs(mimeType);
        return "(function() {" +
                "  fetch('" + safeUrl + "')" +
                "    .then(function(r) { return r.blob(); })" +
                "    .then(function(b) {" +
                "      var reader = new FileReader();" +
                "      reader.onloadend = function() {" +
                "        if (window.DrGeminiBridge && typeof reader.result === 'string') {" +
                "          window.DrGeminiBridge.saveBase64File(reader.result, '" + safeName + "', '" + safeMime + "');" +
                "        }" +
                "      };" +
                "      reader.readAsDataURL(b);" +
                "    })" +
                "    .catch(function(e) { console.error('Blob download failed', e); });" +
                "})();";
    }

    private static String escapeJs(String value) {
        if (value == null) return "";
        return value.replace("\\", "\\\\")
                .replace("'", "\\'")
                .replace("\"", "\\\"")
                .replace("\r", "")
                .replace("\n", "\\n")
                .replace("\u2028", "\\u2028")
                .replace("\u2029", "\\u2029");
    }
}
