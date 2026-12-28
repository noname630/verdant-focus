import {
  createStarterVault,
  type DriveSyncStatus,
  type FocusMode,
  type InstalledAppInfo,
  type NativePermissionsStatus,
  type PersistedTimerState,
  type VerdantVault,
} from './types';

interface VerdantAndroidInterface {
  loadVaultJson(): string;
  saveVaultJson(json: string): boolean;
  loadTimerStateJson(): string;
  getPermissionsStatus(): string;
  openUsageAccessSettings(): void;
  openOverlaySettings(): void;
  requestNotificationPermission(): void;
  requestBatteryExemption(): void;
  getInstalledApps(): string;
  syncGuardService(activeJson: string): void;
  showNativeNotification(title: string, message: string): void;
  launchMindfulPausePreview(appLabel: string, pauseSeconds: number, strictMode: boolean): void;
  // Google Drive Vault (Zero-server Method 1: Android Storage Access Framework -> Google Drive)
  getDriveStatus(): string;
  linkSafDriveFileCreate(): void;
  linkSafDriveFileOpen(): void;
  pushVaultToSafDrive(): string;
  pullVaultFromSafDrive(): string;
  unlinkSafDriveFile(): void;
  // Google Drive API v3 (Zero-server Method 2: Direct OAuth 2.0 PKCE)
  saveOAuthClientId(clientId: string): void;
  startGoogleDriveOAuth(): void;
  disconnectGoogleDriveOAuth(): void;
  pushVaultToGoogleDriveApi(): void;
  pullVaultFromGoogleDriveApi(): void;
}

declare global {
  interface Window {
    VerdantNative?: VerdantAndroidInterface;
    __verdantOnNativeEvent?: (eventName: string, payloadJson: string) => void;
  }
}

const LOCAL_BROWSER_FALLBACK_KEY = 'verdant_offline_vault_v1';
const LOCAL_TIMER_FALLBACK_KEY = 'verdant_offline_timer_v1';

export function isNativeAndroid(): boolean {
  return typeof window !== 'undefined' && Boolean(window.VerdantNative);
}

export function loadLocalVault(): VerdantVault {
  try {
    const raw = window.VerdantNative
      ? window.VerdantNative.loadVaultJson()
      : window.localStorage.getItem(LOCAL_BROWSER_FALLBACK_KEY);
    if (raw && raw.trim().startsWith('{')) {
      const parsed = JSON.parse(raw) as Partial<VerdantVault>;
      const starter = createStarterVault();
      return {
        schemaVersion: 1,
        updatedAt: parsed.updatedAt || starter.updatedAt,
        profile: { ...starter.profile, ...(parsed.profile || {}) },
        blockedItems: Array.isArray(parsed.blockedItems) ? parsed.blockedItems : starter.blockedItems,
        focusBlocks: Array.isArray(parsed.focusBlocks) ? parsed.focusBlocks : starter.focusBlocks,
        focusSessions: Array.isArray(parsed.focusSessions) ? parsed.focusSessions : [],
        reminders: Array.isArray(parsed.reminders) ? parsed.reminders : starter.reminders,
      };
    }
  } catch {
    // Fall back to starter vault
  }
  const fresh = createStarterVault();
  saveLocalVault(fresh);
  return fresh;
}

export function saveLocalVault(vault: VerdantVault): boolean {
  const stamped: VerdantVault = {
    ...vault,
    updatedAt: new Date().toISOString(),
  };
  const serialized = JSON.stringify(stamped);
  try {
    if (window.VerdantNative) {
      return window.VerdantNative.saveVaultJson(serialized);
    }
    window.localStorage.setItem(LOCAL_BROWSER_FALLBACK_KEY, serialized);
    return true;
  } catch {
    return false;
  }
}

export function loadPersistedTimerState(): PersistedTimerState | null {
  try {
    const raw = window.VerdantNative
      ? window.VerdantNative.loadTimerStateJson()
      : window.localStorage.getItem(LOCAL_TIMER_FALLBACK_KEY);
    if (raw && raw.trim().startsWith('{')) {
      return JSON.parse(raw) as PersistedTimerState;
    }
  } catch {
    // ignore
  }
  return null;
}

export function getPermissionsStatus(): NativePermissionsStatus {
  if (window.VerdantNative) {
    try {
      return JSON.parse(window.VerdantNative.getPermissionsStatus()) as NativePermissionsStatus;
    } catch {
      // fall through
    }
  }
  return {
    isAndroid: false,
    usageAccessGranted: false,
    overlayGranted: false,
    notificationsGranted: false,
    batteryUnrestricted: false,
    guardServiceRunning: false,
  };
}

export function getInstalledApps(): InstalledAppInfo[] {
  if (!window.VerdantNative) return [];
  try {
    return JSON.parse(window.VerdantNative.getInstalledApps()) as InstalledAppInfo[];
  } catch {
    return [];
  }
}

export function getDriveSyncStatus(): DriveSyncStatus {
  if (window.VerdantNative) {
    try {
      return JSON.parse(window.VerdantNative.getDriveStatus()) as DriveSyncStatus;
    } catch {
      // fall through
    }
  }
  return {
    safLinked: false,
    safFileName: '',
    safLastSyncedAt: '',
    oauthConnected: false,
    oauthEmail: '',
    oauthClientId: '',
    oauthLastSyncedAt: '',
    oauthFileId: '',
  };
}

export function syncNativeGuardService(payload: {
  timerRunning: boolean;
  timerTitle: string;
  focusMode: FocusMode;
  plannedMinutes: number;
  strictMode: boolean;
  resistedUrges: number;
  timerEndsAtMs: number | null;
  vault: VerdantVault;
}): void {
  try {
    if (!window.VerdantNative) {
      window.localStorage.setItem(
        LOCAL_TIMER_FALLBACK_KEY,
        JSON.stringify({
          timerRunning: payload.timerRunning,
          timerTitle: payload.timerTitle,
          focusMode: payload.focusMode,
          plannedMinutes: payload.plannedMinutes,
          strictMode: payload.strictMode,
          resistedUrges: payload.resistedUrges,
          timerEndsAtMs: payload.timerEndsAtMs,
        })
      );
      return;
    }
    window.VerdantNative.syncGuardService(JSON.stringify(payload));
  } catch {
    // ignore
  }
}

export function triggerNativeNotification(title: string, message: string): void {
  if (window.VerdantNative) {
    window.VerdantNative.showNativeNotification(title, message);
  }
}
