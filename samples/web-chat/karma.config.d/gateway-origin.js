// Keep the Gateway sample off the ports shared by parallel SDK Karma suites.
config.set({
  hostname: '127.0.0.1',
  listenAddress: '127.0.0.1',
  port: 19081,
});
