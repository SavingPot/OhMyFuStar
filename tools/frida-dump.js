// Runtime recon for com.systoon.fushida (福star).
// Hooks framework-level WebView / OkHttp APIs, which app packing does not affect.
//
// Usage:
//   frida -U -f com.systoon.fushida -l tools/frida-dump.js
//   (append --no-pause if the app should not wait for input)
//
// Then open the timetable page in the app and watch the console for:
//   WebView.loadUrl        -> H5 module URLs (where the timetable lives)
//   addJavascriptInterface -> bridge object name (likely toonJSBridge)
//   evaluateJavascript     -> native -> H5 messages
//   okhttp                 -> JSON API calls

function ts() {
  var d = new Date();
  function p(n) { return (n < 10 ? "0" : "") + n; }
  return p(d.getHours()) + ":" + p(d.getMinutes()) + ":" + p(d.getSeconds()) + "." + d.getMilliseconds();
}

function log(tag, msg) {
  console.log("[" + ts() + "][" + tag + "] " + msg);
}

Java.perform(function () {
  var WebView = Java.use("android.webkit.WebView");

  // Every page load, including server-delivered H5 modules.
  WebView.loadUrl.overloads.forEach(function (m) {
    m.implementation = function () {
      try { log("WebView.loadUrl", String(arguments[0])); } catch (e) {}
      return m.apply(this, arguments);
    };
  });

  WebView.loadDataWithBaseURL.overloads.forEach(function (m) {
    m.implementation = function (base, data) {
      try { log("WebView.loadData", String(base)); } catch (e) {}
      return m.apply(this, arguments);
    };
  });

  // Which JS bridge objects does the app expose to H5?
  try {
    WebView.addJavascriptInterface.overloads.forEach(function (m) {
      m.implementation = function (obj, name) {
        try {
          log("addJavascriptInterface", name + " <- " + obj.getClass().getName());
        } catch (e) {}
        return m.apply(this, arguments);
      };
    });
  } catch (e) {
    log("addJavascriptInterface", "hook skipped: " + e);
  }

  // native -> H5 messages (AEJSBridge._handleMessageFromNative payload)
  try {
    WebView.evaluateJavascript.overloads.forEach(function (m) {
      m.implementation = function (js) {
        var s = String(js);
        if (s.indexOf("_handleMessageFromNative") >= 0 || s.indexOf("AEJSBridge") >= 0) {
          log("evaluateJavascript", s.length > 400 ? s.slice(0, 400) + "..." : s);
        }
        return m.apply(this, arguments);
      };
    });
  } catch (e) {
    log("evaluateJavascript", "hook skipped: " + e);
  }

  // JSON API calls.
  try {
    var Builder = Java.use("okhttp3.Request$Builder");
    Builder.build.implementation = function () {
      var req = this.build();
      try {
        log("okhttp", req.method() + " " + req.url().toString());
      } catch (e) {}
      return req;
    };
  } catch (e) {
    log("okhttp", "hook skipped (OkHttp not present here): " + e);
  }

  // toon:// deep links and third-party jumps.
  try {
    var Activity = Java.use("android.app.Activity");
    Activity.startActivity.overloads.forEach(function (m) {
      m.implementation = function (intent) {
        try {
          log("startActivity", String(intent.getData()));
        } catch (e) {}
        return m.apply(this, arguments);
      };
    });
  } catch (e) {
    log("startActivity", "hook skipped: " + e);
  }

  log("ready", "hooks installed");
});