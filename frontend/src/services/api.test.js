import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import toast from 'react-hot-toast';
import api from './api';

vi.mock('react-hot-toast', () => ({
    default: {
        error: vi.fn(),
        success: vi.fn()
    }
}));

describe('api response interceptor - silent flag & 401 cleanup', () => {
    let originalAdapter;
    let consoleErrorSpy;

    beforeEach(() => {
        vi.clearAllMocks();
        localStorage.clear();
        sessionStorage.clear();
        originalAdapter = api.defaults.adapter;
        consoleErrorSpy = vi.spyOn(console, 'error').mockImplementation(() => {});
    });

    afterEach(() => {
        api.defaults.adapter = originalAdapter;
        consoleErrorSpy.mockRestore();
        window.history.replaceState({}, '', '/');
    });

    it('suppresses toast.error when silent: true is set on request config', async () => {
        api.defaults.adapter = vi.fn((config) => Promise.reject({
            config,
            response: { status: 500, data: { message: 'Internal Server Error' } },
            message: 'Request failed'
        }));

        await expect(api.get('/reportes/estadisticas', { silent: true })).rejects.toMatchObject({
            response: { status: 500 }
        });
        expect(toast.error).not.toHaveBeenCalled();
    });

    it('emits toast.error once for standard errors without silent flag', async () => {
        api.defaults.adapter = vi.fn((config) => Promise.reject({
            config,
            response: { status: 400, data: { message: 'Solicitud inválida' } },
            message: 'Bad Request'
        }));

        await expect(api.get('/reportes/estadisticas')).rejects.toMatchObject({
            response: { status: 400 }
        });
        expect(toast.error).toHaveBeenCalledTimes(1);
        expect(toast.error).toHaveBeenCalledWith('Solicitud inválida');
    });

    it('clears auth storage and skips hard redirect when already on /login on 401', async () => {
        window.history.replaceState({}, '', '/login');
        localStorage.setItem('jwt', 'stale-jwt');
        localStorage.setItem('userEmail', 'u@test.com');
        localStorage.setItem('userName', 'User');

        api.defaults.adapter = vi.fn((config) => Promise.reject({
            config,
            response: { status: 401, data: { message: 'Token expirado' } },
            message: 'Unauthorized'
        }));

        await expect(api.get('/reportes/estadisticas', { silent: true })).rejects.toMatchObject({
            response: { status: 401 }
        });
        expect(localStorage.getItem('jwt')).toBeNull();
        expect(localStorage.getItem('userEmail')).toBeNull();
        expect(localStorage.getItem('userName')).toBeNull();
        expect(sessionStorage.getItem('pendingAuthError')).toBe('Token expirado');
    });
});
