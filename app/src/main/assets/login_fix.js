/* 云盘音乐 · Android 版 — 原创作品 · 作者：栖叶 · Copyright (c) 2026 栖叶 */
(function () {
  var host = location.hostname;
  if (host === 'cloud.189.cn') {
    fixCloudPage();
  } else if (host === 'open.e.189.cn') {
    fixOpenLoginFrame();
  }

  // 天翼云盘登录页（父页面）：
  // 桌面登录页是 1200px 宽的广告落地页 + 一个 400x400 的开放平台登录 iframe。
  // 手机上整页会被缩放/横向裁切，拖动 iframe 里的滑块又会变成滚父页面。
  // 这里只留登录 iframe，外用白色遮罩盖住其它内容，并取消父页面滚动。
  function fixCloudPage() {
    // 登录成功后同一 WebView 会跳到云盘主页；那里不能套遮罩。
    if (!/^\/web\/login/.test(location.pathname)) return;
    var layoutLogged = false;
    function ensureViewport() {
      var head = document.head || document.documentElement;
      if (!head) return;
      var m = document.querySelector('meta[name="viewport"]');
      if (!m) {
        m = document.createElement('meta');
        m.setAttribute('name', 'viewport');
        head.appendChild(m);
      }
      if (m.getAttribute('content') !== 'width=400,user-scalable=no') {
        m.setAttribute('content', 'width=400,user-scalable=no');
      }
    }
    function ensureStyle() {
      var head = document.head || document.documentElement;
      if (!head || document.getElementById('dsh-login-style')) return;
      var st = document.createElement('style');
      st.id = 'dsh-login-style';
      st.textContent = 'html,body{width:100%!important;height:100%!important;margin:0!important;padding:0!important;overflow:hidden!important;background:#fff!important;}';
      head.appendChild(st);
    }
    function ensureBackdrop() {
      if (!document.body || document.getElementById('dsh-login-backdrop')) return;
      var d = document.createElement('div');
      d.id = 'dsh-login-backdrop';
      d.style.cssText = 'position:fixed!important;left:0!important;top:0!important;right:0!important;bottom:0!important;'
          + 'width:100vw!important;height:100vh!important;margin:0!important;padding:0!important;'
          + 'background:#fff!important;z-index:2147483600!important;';
      document.body.appendChild(d);
    }
    function hasLoginUi() {
      return !!(document.getElementById('udb_login')
          || /扫码登录|账号登录/.test((document.body && document.body.innerText) || ''));
    }
    // 登录成功后 URL 可能仍停在 /web/login，但云盘主页已加载；这时不能再盖白色遮罩，
    // 否则用户看到一整块白色页面（随后 App 会自动进入曲库）。
    function removeOverlay() {
      var b = document.getElementById('dsh-login-backdrop');
      if (b) b.parentNode.removeChild(b);
      var s = document.getElementById('dsh-login-style');
      if (s) s.parentNode.removeChild(s);
    }
    function fixFrame() {
      var f = document.getElementById('udb_login');
      if (!f) return false;
      // 清掉祖先上会让 position:fixed 失效 / 被裁剪 / 压到遮罩下面 的样式
      var a = f.parentElement;
      while (a && a !== document.documentElement) {
        var cs = window.getComputedStyle(a);
        if (cs.transform !== 'none') a.style.setProperty('transform', 'none', 'important');
        if (cs.filter !== 'none') a.style.setProperty('filter', 'none', 'important');
        if (cs.perspective !== 'none') a.style.setProperty('perspective', 'none', 'important');
        if (cs.contain !== 'none') a.style.setProperty('contain', 'none', 'important');
        if (cs.willChange !== 'auto') a.style.setProperty('will-change', 'auto', 'important');
        if (cs.overflow !== 'visible') a.style.setProperty('overflow', 'visible', 'important');
        if (cs.zIndex !== 'auto') a.style.setProperty('z-index', 'auto', 'important');
        if (cs.opacity !== '1') a.style.setProperty('opacity', '1', 'important');
        a = a.parentElement;
      }
      var s = f.style;
      s.setProperty('position', 'fixed', 'important');
      s.setProperty('left', '50%', 'important');
      // 没键盘时上下居中；键盘弹出把 WebView 压矮时贴着顶部，避免登录框顶部 tab 被裁掉
      s.setProperty('top', Math.max(0, (window.innerHeight - 400) / 2) + 'px', 'important');
      s.setProperty('transform', 'translateX(-50%)', 'important');
      s.setProperty('width', '400px', 'important');
      s.setProperty('height', '400px', 'important');
      s.setProperty('margin', '0', 'important');
      s.setProperty('border', '0', 'important');
      s.setProperty('z-index', '2147483647', 'important');
      s.setProperty('visibility', 'visible', 'important');
      s.setProperty('opacity', '1', 'important');
      return true;
    }
    function apply() {
      ensureViewport();
      if (!hasLoginUi()) {
        removeOverlay();
        return;
      }
      ensureStyle();
      ensureBackdrop();
      if (!layoutLogged && fixFrame()) {
        layoutLogged = true;
        console.log('login-fix: cloud layout applied');
      }
    }
    if (document.readyState === 'loading') {
      document.addEventListener('DOMContentLoaded', apply);
    } else {
      apply();
    }
    setInterval(apply, 400);
    try {
      var mo = new MutationObserver(function () { ensureViewport(); });
      mo.observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['content'] });
    } catch (e) {}
  }

  // open.e.189.cn 登录框：
  // 里面的 21cn 滑块只在滑块上注册了 mousedown / mousemove / mouseup，
  // 触摸拖动不会触发这些鼠标事件，而且默认手势会把滚动传给父页面。
  // 这里把按住滑块的 touch 序列同步翻译成鼠标事件，并在滑动期间阻止默认手势。
  function fixOpenLoginFrame() {
    var dragging = false;
    var touchId = null;
    var slider = null;
    function sliderOf(target) {
      return (target && target.closest) ? target.closest('#j__21cn_ecaptch_slider') : null;
    }
    function fireMouse(type, target, touch, buttons) {
      if (!target) target = document.body;
      var ev = new MouseEvent(type, {
        bubbles: true,
        cancelable: true,
        view: window,
        detail: 1,
        screenX: touch.screenX,
        screenY: touch.screenY,
        clientX: touch.clientX,
        clientY: touch.clientY,
        button: 0,
        buttons: buttons
      });
      target.dispatchEvent(ev);
    }
    document.addEventListener('touchstart', function (e) {
      if (e.touches && e.touches.length > 1) return;
      var sl = sliderOf(e.target);
      if (!sl) return;
      var t = e.changedTouches && e.changedTouches[0];
      if (!t) return;
      e.preventDefault();
      dragging = true;
      touchId = t.identifier;
      slider = sl;
      fireMouse('mousedown', e.target, t, 1);
    }, { capture: true, passive: false });
    document.addEventListener('touchmove', function (e) {
      if (!dragging) return;
      var t = null;
      for (var i = 0; i < e.changedTouches.length; i++) {
        if (e.changedTouches[i].identifier === touchId) {
          t = e.changedTouches[i];
          break;
        }
      }
      if (!t) return;
      e.preventDefault();
      fireMouse('mousemove', slider, t, 1);
    }, { capture: true, passive: false });
    function endTouch(e) {
      if (!dragging) return;
      var t = null;
      for (var i = 0; i < e.changedTouches.length; i++) {
        if (e.changedTouches[i].identifier === touchId) {
          t = e.changedTouches[i];
          break;
        }
      }
      if (!t) return;
      e.preventDefault();
      dragging = false;
      fireMouse('mouseup', slider, t, 0);
      touchId = null;
      slider = null;
    }
    document.addEventListener('touchend', endTouch, { capture: true, passive: false });
    document.addEventListener('touchcancel', endTouch, { capture: true, passive: false });
    console.log('login-fix: iframe touch bridge installed');
  }
})();
