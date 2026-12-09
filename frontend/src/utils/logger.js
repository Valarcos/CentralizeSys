/* eslint-disable no-console */
/**
 * Centralized developer logging utility.
 * In development (npm run dev), logs are printed to DevTools (F12) for debugging.
 * In production builds (Vite build), esbuild strips raw console calls and this logger
 * remains safe and silent in client DevTools.
 */
const isDev = import.meta.env.DEV;

export const logger = {
    log: (...args) => {
        if (isDev) {
            console.log(...args);
        }
    },
    warn: (...args) => {
        if (isDev) {
            console.warn(...args);
        }
    },
    error: (...args) => {
        if (isDev) {
            console.error(...args);
        }
    },
    info: (...args) => {
        if (isDev) {
            console.info(...args);
        }
    }
};

export default logger;
