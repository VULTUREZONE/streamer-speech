(function() {
  if (window.__streamerSpeechInjected) return;
  window.__streamerSpeechInjected = true;

  const seenIds = new Set();
  let notifiedAuth = false;
  let switchedLiveChat = false;

  function triggerAuthFallback(reason) {
    if (notifiedAuth) return;
    notifiedAuth = true;
    if (window.YTBridge && window.YTBridge.onNeedAuth) {
      window.YTBridge.onNeedAuth(reason);
    }
  }

  function trySwitchToLiveChat() {
    if (switchedLiveChat) return;
    try {
      const label = document.querySelector('#view-selector #label-text, yt-live-chat-header-renderer #label-text');
      if (label && label.textContent && label.textContent.toLowerCase().includes('live chat')) {
        switchedLiveChat = true;
        return;
      }
      const trigger = document.querySelector('#view-selector #trigger, yt-live-chat-header-renderer yt-dropdown-menu #trigger');
      if (!trigger) return;
      trigger.click();
      setTimeout(() => {
        try {
          const items = Array.from(document.querySelectorAll('tp-yt-paper-listbox a, yt-live-chat-header-renderer tp-yt-paper-item'));
          const liveItem = items.find(el => (el.textContent || '').toLowerCase().includes('live chat'));
          if (liveItem) {
            liveItem.click();
            switchedLiveChat = true;
          } else {
            document.body && document.body.click();
          }
        } catch (e) {}
      }, 300);
    } catch (e) {}
  }

  function extractAvatar(node) {
    try {
      const img = node.querySelector('#author-photo img#img, #author-photo img, yt-img-shadow img');
      if (!img) return '';
      let url = (img.getAttribute('src') || img.getAttribute('data-src') || img.src || '').trim();
      if (!url || url.startsWith('data:')) return '';
      if (url.startsWith('//')) url = 'https:' + url;
      return url;
    } catch (e) {
      return '';
    }
  }

  function checkPrivateOrBlocked() {
    const text = (document.body && document.body.innerText || '').toLowerCase();
    const hasChatList = !!document.querySelector('#items.yt-live-chat-item-list-renderer');
    if (!hasChatList) {
      if (
        text.includes('members-only') ||
        text.includes('private video') ||
        text.includes('sign in to') ||
        text.includes('chat is unavailable') ||
        text.includes('video unavailable')
      ) {
        triggerAuthFallback('Private or members-only chat detected');
        return true;
      }
    }
    return false;
  }

  function parseNode(node) {
    if (!node || node.nodeType !== 1) return;
    const tag = (node.tagName || '').toLowerCase();
    if (
      tag !== 'yt-live-chat-text-message-renderer' &&
      tag !== 'yt-live-chat-paid-message-renderer' &&
      tag !== 'yt-live-chat-membership-item-renderer'
    ) {
      return;
    }

    const msgId = node.id || (Date.now() + '_' + Math.random().toString(36).slice(2));
    if (seenIds.has(msgId)) return;
    seenIds.add(msgId);
    if (seenIds.size > 1500) {
      const first = seenIds.values().next().value;
      seenIds.delete(first);
    }

    const authorEl = node.querySelector('#author-name');
    const msgEl = node.querySelector('#message');
    const amountEl = node.querySelector('#purchase-amount');

    const author = authorEl ? authorEl.textContent.trim() : 'Viewer';
    const avatarUrl = extractAvatar(node);
    let message = '';
    if (msgEl) {
      message = Array.from(msgEl.childNodes).map(c => {
        if (c.nodeType === 3) return c.textContent;
        if (c.tagName && c.tagName.toLowerCase() === 'img') {
          return c.getAttribute('alt') || '';
        }
        return c.textContent || '';
      }).join('').trim();
    }
    if (!message && amountEl) {
      message = 'Sent Super Chat ' + amountEl.textContent.trim();
    }
    if (!message) return;

    const authorType = (node.getAttribute('author-type') || '').toLowerCase();
    const isOwner = authorType === 'owner';
    const isMod = authorType === 'moderator';
    const isMember = authorType === 'member' || tag === 'yt-live-chat-membership-item-renderer';
    const isSuperChat = tag === 'yt-live-chat-paid-message-renderer';
    const superAmount = amountEl ? amountEl.textContent.trim() : '';

    if (window.YTBridge && window.YTBridge.onMessage) {
      window.YTBridge.onMessage(JSON.stringify({
        id: msgId,
        author: author,
        message: message,
        avatarUrl: avatarUrl,
        isOwner: isOwner,
        isMod: isMod,
        isMember: isMember,
        isSuperChat: isSuperChat,
        superAmount: superAmount
      }));
    }
  }

  const observer = new MutationObserver(mutations => {
    for (const m of mutations) {
      for (const n of m.addedNodes) {
        parseNode(n);
        if (n.querySelectorAll) {
          n.querySelectorAll('yt-live-chat-text-message-renderer, yt-live-chat-paid-message-renderer, yt-live-chat-membership-item-renderer').forEach(parseNode);
        }
      }
    }
  });

  let attempts = 0;
  function attach() {
    attempts++;
    if (checkPrivateOrBlocked()) return;
    const items = document.querySelector('#items.yt-live-chat-item-list-renderer');
    if (!items) {
      if (attempts >= 12) {
        triggerAuthFallback('Chat list unavailable in public view');
        return;
      }
      setTimeout(attach, 1000);
      return;
    }
    observer.observe(items, { childList: true, subtree: true });
    setTimeout(trySwitchToLiveChat, 600);
    if (window.YTBridge && window.YTBridge.onStatus) {
      window.YTBridge.onStatus('Public chat connected (0 quota)');
    }
  }

  attach();
})();
