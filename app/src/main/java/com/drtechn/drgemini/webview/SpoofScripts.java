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

    public static String buildBlobDownloadJs(String blobUrl, String token, String mimeType) {
        String safeUrl = escapeJs(blobUrl);
        String safeToken = escapeJs(token);
        String safeMime = escapeJs(mimeType);
        return "(function() {" +
                "  var bridge = window.DrGeminiBridge;" +
                "  if (!bridge) return 'NO_BRIDGE';" +
                "  var usePostMessage = typeof bridge.postMessage === 'function';" +
                "  if (!usePostMessage && typeof bridge.beginBlobSave !== 'function') return 'NO_BRIDGE';" +
                "  if (typeof fetch !== 'function' || typeof FileReader !== 'function') return 'UNSUPPORTED';" +
                "  var token = '" + safeToken + "';" +
                "  var fallbackMime = '" + safeMime + "'.replace(/[\\r\\n]+/g, '');" +
                "  var CHUNK_SIZE = 393216;" +

                "  var sendPostMsg = function(payload) {" +
                "    return new Promise(function(resolve, reject) {" +
                "      if (!window.__drGeminiBridgePending) {" +
                "        window.__drGeminiBridgePending = new Map();" +
                "      }" +
                "      if (window.__drGeminiBridgeBound !== bridge) {" +
                "        bridge.onmessage = function(ev) {" +
                "          var data = ev && typeof ev.data === 'string' ? ev.data : '';" +
                "          var sep = data.indexOf('|');" +
                "          if (sep <= 0) return;" +
                "          var tk = data.substring(0, sep);" +
                "          var status = data.substring(sep + 1);" +
                "          var waiter = window.__drGeminiBridgePending.get(tk);" +
                "          if (waiter) {" +
                "            window.__drGeminiBridgePending.delete(tk);" +
                "            waiter(status);" +
                "          }" +
                "        };" +
                "        window.__drGeminiBridgeBound = bridge;" +
                "      }" +
                "      var timer = setTimeout(function() {" +
                "        window.__drGeminiBridgePending.delete(token);" +
                "        reject(new Error('Bridge timeout'));" +
                "      }, 30000);" +
                "      window.__drGeminiBridgePending.set(token, function(status) {" +
                "        clearTimeout(timer);" +
                "        if (status === 'OK' || status === 'DONE') {" +
                "          resolve(status);" +
                "        } else {" +
                "          reject(new Error('Bridge status: ' + status));" +
                "        }" +
                "      });" +
                "      try {" +
                "        bridge.postMessage(payload);" +
                "      } catch (err) {" +
                "        clearTimeout(timer);" +
                "        window.__drGeminiBridgePending.delete(token);" +
                "        reject(err);" +
                "      }" +
                "    });" +
                "  };" +

                "  var readSliceAsDataUrl = function(slice) {" +
                "    return new Promise(function(resolve, reject) {" +
                "      var reader = new FileReader();" +
                "      reader.onload = function() {" +
                "        if (typeof reader.result === 'string') resolve(reader.result);" +
                "        else reject(new Error('Empty slice'));" +
                "      };" +
                "      reader.onerror = function() {" +
                "        reject(reader.error || new Error('FileReader error'));" +
                "      };" +
                "      reader.readAsDataURL(slice);" +
                "    });" +
                "  };" +

                "  var abortTransfer = function() {" +
                "    try {" +
                "      if (usePostMessage) {" +
                "        bridge.postMessage('ABORT\\n' + token);" +
                "      } else if (typeof bridge.abortBlobSave === 'function') {" +
                "        bridge.abortBlobSave(token);" +
                "      }" +
                "    } catch (e) {}" +
                "  };" +

                "  try {" +
                "    fetch('" + safeUrl + "')" +
                "      .then(function(r) {" +
                "        if (!r.ok) throw new Error('HTTP ' + r.status);" +
                "        return r.blob();" +
                "      })" +
                "      .then(function(b) {" +
                "        var mime = (b && b.type) ? String(b.type).replace(/[\\r\\n]+/g, '') : fallbackMime;" +
                "        var total = (b && typeof b.size === 'number' && isFinite(b.size) && b.size >= 0) ? b.size : 0;" +
                "        var startPromise = usePostMessage" +
                "          ? sendPostMsg('BEGIN\\n' + token + '\\n' + total + '\\n' + mime)" +
                "          : (typeof bridge.beginBlobSave === 'function' && bridge.beginBlobSave(token, String(total), mime)" +
                "              ? Promise.resolve('OK')" +
                "              : Promise.reject(new Error('Begin rejected')));" +
                "        return startPromise.then(function() {" +
                "          var offset = 0;" +
                "          var pump = function() {" +
                "            if (offset >= total) {" +
                "              return usePostMessage" +
                "                ? sendPostMsg('FINISH\\n' + token)" +
                "                : (bridge.finishBlobSave(token) ? Promise.resolve('DONE') : Promise.reject(new Error('Finish failed')));" +
                "            }" +
                "            var end = Math.min(offset + CHUNK_SIZE, total);" +
                "            var slice = b.slice(offset, end);" +
                "            offset = end;" +
                "            return readSliceAsDataUrl(slice).then(function(dataUrl) {" +
                "              if (usePostMessage) {" +
                "                return sendPostMsg('CHUNK\\n' + token + '\\n' + dataUrl).then(pump);" +
                "              }" +
                "              if (!bridge.appendBlobChunk(token, dataUrl)) {" +
                "                throw new Error('Chunk rejected');" +
                "              }" +
                "              return pump();" +
                "            });" +
                "          };" +
                "          return pump();" +
                "        });" +
                "      })" +
                "      .catch(function(e) {" +
                "        console.error('Blob download failed', e);" +
                "        abortTransfer();" +
                "      });" +
                "    return 'STARTED';" +
                "  } catch (syncErr) {" +
                "    console.error('Blob download failed', syncErr);" +
                "    return 'FAILED';" +
                "  }" +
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
