const { getDefaultConfig, mergeConfig } = require('@react-native/metro-config');

/**
 * Metro configuration
 * https://reactnative.dev/docs/metro
 *
 * @type {import('@react-native/metro-config').MetroConfig}
 */
// Metro must see the real dependency tree when local worktrees share a junction.
const fs = require("node:fs");
const path = require("node:path");
const modules = fs.realpathSync(path.join(__dirname, "node_modules"));
const config = modules === path.join(__dirname, "node_modules") ? {} : {watchFolders:[modules], resolver:{nodeModulesPaths:[modules]}};

module.exports = mergeConfig(getDefaultConfig(__dirname), config);
