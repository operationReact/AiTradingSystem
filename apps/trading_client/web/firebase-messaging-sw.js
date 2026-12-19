// Web push requires a public Firebase project configuration generated for this origin.
// Install the notification click handler BEFORE firebase imports.
self.addEventListener('notificationclick', event => {
  const data = event.notification.data || {};
  const id = data.notificationId || data.FCM_MSG?.data?.notificationId;
  if (typeof id !== 'string' || !/^[0-9a-fA-F-]{36}$/.test(id)) return;
  event.notification.close();
  event.stopImmediatePropagation();
  const target = new URL('/', self.location.origin);
  target.searchParams.set('minttickNotification', id);
  event.waitUntil(self.clients.openWindow(target.href));
});
importScripts('/minttick-firebase-config.js');
if (self.MINTTICK_FIREBASE_WEB_CONFIG) {
  importScripts('https://www.gstatic.com/firebasejs/10.14.1/firebase-app-compat.js');
  importScripts('https://www.gstatic.com/firebasejs/10.14.1/firebase-messaging-compat.js');
  firebase.initializeApp(self.MINTTICK_FIREBASE_WEB_CONFIG);
  firebase.messaging(); // FCM notification payload is displayed by SDK, not duplicated here.
}
