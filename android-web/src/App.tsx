import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import {
  BarChart3,
  Bell,
  CalendarClock,
  CheckCircle2,
  Cloud,
  Download,
  Flame,
  FolderLock,
  HardDrive,
  Lock,
  Pause,
  Play,
  Plus,
  RefreshCw,
  RotateCcw,
  Shield,
  Sparkles,
  Timer,
  Trash2,
  Unlock,
  Upload,
  X,
} from 'lucide-react';
import {
  ALL_DAYS,
  getLast7DateKeys,
  getTodayDateKey,
  makeId,
  type BlockedItem,
  type BlockMode,
  type DriveSyncStatus,
  type FocusMode,
  type InstalledAppInfo,
  type NativePermissionsStatus,
  type ReminderKind,
  type VerdantVault,
  type Weekday,
} from './types';
import {
  getDriveSyncStatus,
  getInstalledApps,
  getPermissionsStatus,
  isNativeAndroid,
  loadLocalVault,
  loadPersistedTimerState,
  saveLocalVault,
  syncNativeGuardService,
  triggerNativeNotification,
} from './nativeBridge';
import { playChime } from './sound';

type Tab = 'focus' | 'blocker' | 'blocks' | 'nudges' | 'progress' | 'drive';

interface ConfirmDialogState {
  title: string;
  actionLabel: string;
  target: string;
  summary: string;
  onConfirm: () => void;
}

export function App() {
  const [tab, setTab] = useState<Tab>('focus');
  const [vault, setVault] = useState<VerdantVault>(() => loadLocalVault());
  const [perms, setPerms] = useState<NativePermissionsStatus>(() => getPermissionsStatus());
  const [driveStatus, setDriveStatus] = useState<DriveSyncStatus>(() => getDriveSyncStatus());
  const [installedApps, setInstalledApps] = useState<InstalledAppInfo[]>([]);
  const [appSearch, setAppSearch] = useState('');
  const [toast, setToast] = useState<string | null>(null);
  const [confirmDialog, setConfirmDialog] = useState<ConfirmDialogState | null>(null);

  // Restore any active wall-clock timer persisted on disk (survives minimizing or swiping app closed)
  const initialTimer = useMemo(() => loadPersistedTimerState(), []);
  const initialRunning = Boolean(
    initialTimer?.timerRunning &&
      initialTimer.timerEndsAtMs &&
      initialTimer.timerEndsAtMs > Date.now()
  );

  // Focus timer state
  const [focusMode, setFocusMode] = useState<FocusMode>(initialTimer?.focusMode || 'pomodoro');
  const [customMinutes, setCustomMinutes] = useState(
    initialTimer?.focusMode === 'custom' && initialTimer.plannedMinutes
      ? initialTimer.plannedMinutes
      : 40
  );
  const [sessionTitle, setSessionTitle] = useState(
    initialTimer?.timerTitle || 'Deep focus sprint'
  );
  const [strictMode, setStrictMode] = useState(
    initialRunning ? Boolean(initialTimer?.strictMode) : vault.profile.strictModeDefault
  );
  const [running, setRunning] = useState(initialRunning);
  const [timerEndsAtMs, setTimerEndsAtMs] = useState<number | null>(
    initialRunning ? (initialTimer?.timerEndsAtMs ?? null) : null
  );
  const [secondsLeft, setSecondsLeft] = useState(() => {
    if (initialRunning && initialTimer?.timerEndsAtMs) {
      return Math.max(0, Math.ceil((initialTimer.timerEndsAtMs - Date.now()) / 1000));
    }
    const modeInit = initialTimer?.focusMode || 'pomodoro';
    const minsInit =
      modeInit === 'pomodoro' ? 25 : modeInit === 'deep_work' ? 50 : initialTimer?.plannedMinutes || 40;
    return minsInit * 60;
  });
  const [resistedUrges, setResistedUrges] = useState(
    initialRunning ? initialTimer?.resistedUrges || 0 : 0
  );
  const [holdPct, setHoldPct] = useState(0);
  const holdRef = useRef<number | null>(null);
  const doneRef = useRef(false);

  // Form states
  const [newRuleId, setNewRuleId] = useState('');
  const [newRuleLabel, setNewRuleLabel] = useState('');
  const [newRuleMode, setNewRuleMode] = useState<BlockMode>('mindful_pause');
  const [newRuleLimit, setNewRuleLimit] = useState(25);
  const [newRuleStrict, setNewRuleStrict] = useState(false);

  const [blkTitle, setBlkTitle] = useState('');
  const [blkStart, setBlkStart] = useState('09:00');
  const [blkEnd, setBlkEnd] = useState('12:00');
  const [blkDays, setBlkDays] = useState<Weekday[]>(['Mon', 'Tue', 'Wed', 'Thu', 'Fri']);
  const [blkStrict, setBlkStrict] = useState(true);

  const [remTitle, setRemTitle] = useState('');
  const [remKind, setRemKind] = useState<ReminderKind>('break');
  const [remInterval, setRemInterval] = useState(30);
  const [remMsg, setRemMsg] = useState('Look away from your screen and relax your shoulders.');

  const [clientIdDraft, setClientIdDraft] = useState(driveStatus.oauthClientId);

  const notify = useCallback((msg: string) => {
    setToast(msg);
    window.setTimeout(() => {
      setToast((curr) => (curr === msg ? null : curr));
    }, 5000);
  }, []);

  const updateVault = useCallback((updater: (prev: VerdantVault) => VerdantVault) => {
    setVault((prev) => {
      const next = updater(prev);
      saveLocalVault(next);
      return next;
    });
  }, []);

  const plannedMins =
    focusMode === 'pomodoro' ? 25 : focusMode === 'deep_work' ? 50 : Math.max(5, Math.min(180, customMinutes));
  const totalSecs = plannedMins * 60;

  // Re-sync wall-clock timer & vault from native storage whenever app returns to foreground
  const refreshFromNativeStorage = useCallback(() => {
    setPerms(getPermissionsStatus());
    setDriveStatus(getDriveSyncStatus());
    setVault(loadLocalVault());

    const persisted = loadPersistedTimerState();
    if (persisted?.timerRunning && persisted.timerEndsAtMs) {
      const remaining = Math.max(0, Math.ceil((persisted.timerEndsAtMs - Date.now()) / 1000));
      if (remaining > 0) {
        setRunning(true);
        setTimerEndsAtMs(persisted.timerEndsAtMs);
        setSecondsLeft(remaining);
        setStrictMode(Boolean(persisted.strictMode));
      } else {
        setRunning(false);
        setTimerEndsAtMs(null);
        setSecondsLeft((persisted.plannedMinutes || 25) * 60);
      }
    } else if (persisted && !persisted.timerRunning) {
      // Timer was completed in background by FocusGuardService while minimized/closed
      setRunning(false);
      setTimerEndsAtMs(null);
    }
  }, []);

  // Native event callbacks from MainActivity
  useEffect(() => {
    window.__verdantOnNativeEvent = (eventName: string, payloadJson: string) => {
      let data: Record<string, unknown> = {};
      try {
        data = JSON.parse(payloadJson) as Record<string, unknown>;
      } catch {
        // ignore
      }

      if (eventName === 'permissionsChanged') {
        setPerms(getPermissionsStatus());
      } else if (eventName === 'stateResumed') {
        refreshFromNativeStorage();
      } else if (eventName === 'driveStatusChanged') {
        const nextStatus = getDriveSyncStatus();
        setDriveStatus(nextStatus);
        if (nextStatus.oauthClientId) setClientIdDraft(nextStatus.oauthClientId);
        if (typeof data.message === 'string' && data.message) {
          notify(data.message);
        }
      } else if (eventName === 'vaultReplacedFromDrive') {
        const reloaded = loadLocalVault();
        setVault(reloaded);
        setDriveStatus(getDriveSyncStatus());
        notify(
          typeof data.message === 'string'
            ? data.message
            : 'Vault restored directly from your Google Drive.'
        );
      } else if (eventName === 'driveError') {
        notify(typeof data.message === 'string' ? data.message : 'Google Drive sync error.');
      }
    };

    if (isNativeAndroid()) {
      setInstalledApps(getInstalledApps());
    }

    const onVisible = () => {
      if (document.visibilityState === 'visible') {
        refreshFromNativeStorage();
      }
    };
    window.addEventListener('focus', refreshFromNativeStorage);
    document.addEventListener('visibilitychange', onVisible);
    return () => {
      window.removeEventListener('focus', refreshFromNativeStorage);
      document.removeEventListener('visibilitychange', onVisible);
      delete window.__verdantOnNativeEvent;
    };
  }, [notify, refreshFromNativeStorage]);

  // Sync active state with native FocusGuardService whenever vault or timer changes
  useEffect(() => {
    syncNativeGuardService({
      timerRunning: running,
      timerTitle: sessionTitle,
      focusMode,
      plannedMinutes: plannedMins,
      strictMode,
      resistedUrges,
      timerEndsAtMs: running ? timerEndsAtMs : null,
      vault,
    });
  }, [running, sessionTitle, focusMode, plannedMins, strictMode, resistedUrges, timerEndsAtMs, vault]);

  useEffect(() => {
    if (!running && timerEndsAtMs === null) {
      setSecondsLeft(plannedMins * 60);
      doneRef.current = false;
    }
  }, [plannedMins, running, timerEndsAtMs]);

  // Wall-clock driven tick (never drifts or freezes when minimized!)
  useEffect(() => {
    if (!running || !timerEndsAtMs) return;
    const syncRemaining = () => {
      const rem = Math.max(0, Math.ceil((timerEndsAtMs - Date.now()) / 1000));
      setSecondsLeft(rem);
    };
    syncRemaining();
    const id = window.setInterval(syncRemaining, 1000);
    return () => window.clearInterval(id);
  }, [running, timerEndsAtMs]);

  useEffect(() => {
    if (running && timerEndsAtMs && secondsLeft === 0 && !doneRef.current) {
      doneRef.current = true;
      setRunning(false);
      setTimerEndsAtMs(null);
      playChime('complete');
      triggerNativeNotification(
        'Verdant Focus Complete',
        `Completed ${plannedMins} minutes of "${sessionTitle}".`
      );
      updateVault((prev) => ({
        ...prev,
        focusSessions: [
          {
            id: makeId('sess'),
            title: sessionTitle.trim() || 'Focus Session',
            mode: focusMode,
            plannedMinutes: plannedMins,
            completedMinutes: plannedMins,
            strictMode,
            status: 'completed',
            distractionsBlocked: resistedUrges,
            dateKey: getTodayDateKey(),
            completedAt: new Date().toISOString(),
          },
          ...prev.focusSessions,
        ],
      }));
      setResistedUrges(0);
      notify(`Saved ${plannedMins}m session to local vault.`);
    }
  }, [running, timerEndsAtMs, secondsLeft, plannedMins, sessionTitle, focusMode, strictMode, resistedUrges, updateVault, notify]);

  const logCurrentSession = () => {
    const elapsed = Math.max(1, Math.round((totalSecs - secondsLeft) / 60));
    const mins = running || secondsLeft < totalSecs ? elapsed : plannedMins;
    setRunning(false);
    setTimerEndsAtMs(null);
    setSecondsLeft(plannedMins * 60);
    updateVault((prev) => ({
      ...prev,
      focusSessions: [
        {
          id: makeId('sess'),
          title: sessionTitle.trim() || 'Focus Session',
          mode: focusMode,
          plannedMinutes: plannedMins,
          completedMinutes: mins,
          strictMode,
          status: mins >= plannedMins ? 'completed' : 'abandoned',
          distractionsBlocked: resistedUrges,
          dateKey: getTodayDateKey(),
          completedAt: new Date().toISOString(),
        },
        ...prev.focusSessions,
      ],
    }));
    setResistedUrges(0);
    notify(`Logged ${mins}m session offline.`);
  };

  const startHoldUnlock = () => {
    const start = Date.now();
    holdRef.current = window.setInterval(() => {
      const p = Math.min(100, Math.round(((Date.now() - start) / 2500) * 100));
      setHoldPct(p);
      if (p >= 100) {
        if (holdRef.current) window.clearInterval(holdRef.current);
        holdRef.current = null;
        setHoldPct(0);
        setRunning(false);
        setTimerEndsAtMs(null);
        notify('Strict lock released.');
      }
    }, 50);
  };

  const stopHoldUnlock = () => {
    if (holdRef.current) window.clearInterval(holdRef.current);
    holdRef.current = null;
    setHoldPct(0);
  };

  // Derived analytics
  const analytics = useMemo(() => {
    const today = getTodayDateKey();
    let todayMins = 0;
    let totalMins = 0;
    let completed = 0;
    let resisted = 0;
    const byDay = new Map<string, number>();

    for (const s of vault.focusSessions) {
      totalMins += s.completedMinutes;
      resisted += s.distractionsBlocked;
      if (s.status === 'completed') completed += 1;
      if (s.dateKey === today) todayMins += s.completedMinutes;
      byDay.set(s.dateKey, (byDay.get(s.dateKey) || 0) + s.completedMinutes);
    }

    let streak = 0;
    const cursor = new Date();
    if (!byDay.has(getTodayDateKey(cursor))) {
      cursor.setDate(cursor.getDate() - 1);
    }
    while ((byDay.get(getTodayDateKey(cursor)) || 0) > 0) {
      streak += 1;
      cursor.setDate(cursor.getDate() - 1);
    }

    const last7 = getLast7DateKeys().map((d) => ({
      ...d,
      minutes: byDay.get(d.dateKey) || 0,
    }));

    const goalPct = Math.min(100, Math.round((todayMins / Math.max(15, vault.profile.dailyGoalMinutes)) * 100));
    return { todayMins, totalMins, completed, resisted, streak, last7, goalPct };
  }, [vault.focusSessions, vault.profile.dailyGoalMinutes]);

  const mm = String(Math.floor(secondsLeft / 60)).padStart(2, '0');
  const ss = String(secondsLeft % 60).padStart(2, '0');
  const radius = 100;
  const circ = 2 * Math.PI * radius;
  const dashOffset = circ * (1 - (totalSecs - secondsLeft) / Math.max(1, totalSecs));

  const addBlockedRule = (e: FormEvent) => {
    e.preventDefault();
    const idClean = newRuleId.trim().toLowerCase();
    if (!idClean) return;
    if (vault.blockedItems.some((b) => b.identifier === idClean)) {
      notify('This app or site is already guarded.');
      return;
    }
    const isApp = !idClean.includes('/') && idClean.split('.').length >= 3 && !idClean.endsWith('.com');
    const item: BlockedItem = {
      id: makeId('blk'),
      targetType: isApp ? 'app' : 'website',
      identifier: idClean,
      label: (newRuleLabel.trim() || idClean).slice(0, 50),
      mode: newRuleMode,
      dailyLimitMinutes: Math.max(0, Math.min(480, newRuleLimit)),
      strictLocked: newRuleStrict,
      enabled: true,
      createdAt: new Date().toISOString(),
    };
    updateVault((prev) => ({ ...prev, blockedItems: [item, ...prev.blockedItems] }));
    setNewRuleId('');
    setNewRuleLabel('');
    notify(`Added ${item.label} to local guard list.`);
  };

  const quickAddInstalledApp = (app: InstalledAppInfo) => {
    if (vault.blockedItems.some((b) => b.identifier === app.packageName)) {
      notify(`${app.label} is already guarded.`);
      return;
    }
    updateVault((prev) => ({
      ...prev,
      blockedItems: [
        {
          id: makeId('app'),
          targetType: 'app',
          identifier: app.packageName,
          label: app.label,
          mode: 'mindful_pause',
          dailyLimitMinutes: 25,
          strictLocked: false,
          enabled: true,
          createdAt: new Date().toISOString(),
        },
        ...prev.blockedItems,
      ],
    }));
    notify(`Guarding ${app.label} with Mindful Pause.`);
  };

  const addFocusBlock = (e: FormEvent) => {
    e.preventDefault();
    if (!blkTitle.trim() || blkDays.length === 0) return;
    updateVault((prev) => ({
      ...prev,
      focusBlocks: [
        ...prev.focusBlocks,
        {
          id: makeId('sched'),
          title: blkTitle.trim().slice(0, 80),
          startTime: blkStart,
          endTime: blkEnd,
          days: blkDays,
          strictMode: blkStrict,
          enabled: true,
          createdAt: new Date().toISOString(),
        },
      ],
    }));
    setBlkTitle('');
    notify('Saved scheduled focus block locally.');
  };

  const addReminder = (e: FormEvent) => {
    e.preventDefault();
    if (!remTitle.trim()) return;
    updateVault((prev) => ({
      ...prev,
      reminders: [
        ...prev.reminders,
        {
          id: makeId('rem'),
          title: remTitle.trim().slice(0, 80),
          kind: remKind,
          intervalMinutes: Math.max(5, Math.min(480, remInterval)),
          message: remMsg.trim() || 'Pause and breathe.',
          soundEnabled: true,
          enabled: true,
          createdAt: new Date().toISOString(),
        },
      ],
    }));
    setRemTitle('');
    notify('Smart reminder saved offline.');
  };

  const vaultSummaryCounts = `${vault.focusSessions.length} sessions, ${vault.blockedItems.length} guarded apps/sites, ${vault.focusBlocks.length} focus blocks, and ${vault.reminders.length} reminders`;

  const filteredApps = useMemo(() => {
    const q = appSearch.trim().toLowerCase();
    return installedApps
      .filter((a) => !q || a.label.toLowerCase().includes(q) || a.packageName.toLowerCase().includes(q))
      .slice(0, 20);
  }, [installedApps, appSearch]);

  return (
    <div className="mobile-shell">
      <header className="topbar">
        <div className="brand-row">
          <div className="brand-emblem" aria-hidden="true">
            <svg width="20" height="20" viewBox="0 0 64 64" fill="none">
              <path
                d="M32 10C19 17 13 30 16 46c11-3 19-10 23-19-2 12-9 20-17 25 16 3 30-7 31-24 0-8-5-15-21-18z"
                fill="#D6B46C"
              />
            </svg>
          </div>
          <div>
            <div className="brand-title">Verdant</div>
            <div className="brand-sub">Offline · Drive Vault</div>
          </div>
        </div>

        <button
          type="button"
          className={`pill ${driveStatus.safLinked || driveStatus.oauthConnected ? 'pill-sage' : ''}`}
          onClick={() => setTab('drive')}
        >
          <HardDrive size={12} />
          {driveStatus.safLinked || driveStatus.oauthConnected ? 'Drive Linked' : 'Local Only'}
        </button>
      </header>

      <main className="content">
        {/* FOCUS TAB */}
        {tab === 'focus' && (
          <>
            <section className="card card-highlight">
              <div className="mode-tabs">
                {[
                  { id: 'pomodoro' as const, label: 'Pomodoro 25m' },
                  { id: 'deep_work' as const, label: 'Deep 50m' },
                  { id: 'custom' as const, label: `Custom ${customMinutes}m` },
                ].map((m) => (
                  <button
                    key={m.id}
                    type="button"
                    disabled={running}
                    className={`mode-tab ${focusMode === m.id ? 'active' : ''}`}
                    onClick={() => setFocusMode(m.id)}
                  >
                    {m.label}
                  </button>
                ))}
              </div>

              {focusMode === 'custom' && !running && (
                <div style={{ marginBottom: '12px' }}>
                  <label className="label">Duration: {customMinutes} min</label>
                  <input
                    type="range"
                    min={5}
                    max={180}
                    step={5}
                    className="range"
                    value={customMinutes}
                    onChange={(e) => setCustomMinutes(Number(e.target.value))}
                  />
                </div>
              )}

              <div className="timer-ring">
                <svg viewBox="0 0 230 230">
                  <defs>
                    <linearGradient id="goldArc" x1="0%" y1="0%" x2="100%" y2="100%">
                      <stop offset="0%" stopColor="#EAD094" />
                      <stop offset="60%" stopColor="#D6B46C" />
                      <stop offset="100%" stopColor="#57A97E" />
                    </linearGradient>
                  </defs>
                  <circle cx="115" cy="115" r={radius} fill="none" stroke="rgba(214,180,108,0.12)" strokeWidth="7" />
                  <circle
                    cx="115"
                    cy="115"
                    r={radius}
                    fill="none"
                    stroke="url(#goldArc)"
                    strokeWidth="7"
                    strokeLinecap="round"
                    strokeDasharray={circ}
                    strokeDashoffset={dashOffset}
                  />
                </svg>
                <div className="timer-center">
                  <div className="timer-digits">
                    {mm}:{ss}
                  </div>
                  <div className="timer-tag">
                    {running ? (strictMode ? 'Strict Shield Active' : 'Deep Focus') : 'Offline Ready'}
                  </div>
                </div>
              </div>

              <div style={{ marginBottom: '12px' }}>
                <label className="label">Session Intention</label>
                <input
                  className="input"
                  value={sessionTitle}
                  maxLength={100}
                  onChange={(e) => setSessionTitle(e.target.value)}
                />
              </div>

              <div className="grid-2" style={{ marginBottom: '12px' }}>
                {!running ? (
                  <button
                    type="button"
                    className="btn btn-gold"
                    onClick={() => {
                      doneRef.current = false;
                      const secs = secondsLeft > 0 ? secondsLeft : plannedMins * 60;
                      setTimerEndsAtMs(Date.now() + secs * 1000);
                      setRunning(true);
                      playChime('start');
                    }}
                  >
                    <Play size={16} /> Start Focus
                  </button>
                ) : strictMode ? (
                  <button
                    type="button"
                    className="btn btn-danger"
                    onTouchStart={startHoldUnlock}
                    onTouchEnd={stopHoldUnlock}
                    onMouseDown={startHoldUnlock}
                    onMouseUp={stopHoldUnlock}
                    onMouseLeave={stopHoldUnlock}
                  >
                    <Unlock size={15} /> {holdPct > 0 ? `${holdPct}%` : 'Hold to Unlock'}
                  </button>
                ) : (
                  <button
                    type="button"
                    className="btn btn-outline"
                    onClick={() => {
                      if (timerEndsAtMs) {
                        setSecondsLeft(Math.max(1, Math.ceil((timerEndsAtMs - Date.now()) / 1000)));
                      }
                      setRunning(false);
                      setTimerEndsAtMs(null);
                    }}
                  >
                    <Pause size={16} /> Pause
                  </button>
                )}

                <button type="button" className="btn btn-outline" onClick={logCurrentSession}>
                  <CheckCircle2 size={16} /> Log Session
                </button>
              </div>

              <div style={{ display: 'flex', gap: '8px', marginBottom: '12px' }}>
                <button
                  type="button"
                  className="btn btn-ghost btn-sm"
                  disabled={running && strictMode}
                  onClick={() => {
                    setRunning(false);
                    setTimerEndsAtMs(null);
                    setSecondsLeft(plannedMins * 60);
                  }}
                >
                  <RotateCcw size={14} /> Reset
                </button>
                <button
                  type="button"
                  className="btn btn-ghost btn-sm"
                  onClick={() => {
                    setResistedUrges((n) => n + 1);
                    playChime('nudge');
                  }}
                >
                  <Sparkles size={14} /> Resisted Urge ({resistedUrges})
                </button>
                <button
                  type="button"
                  className="btn btn-ghost btn-sm"
                  style={{ marginLeft: 'auto' }}
                  onClick={() => {
                    if (window.VerdantNative) {
                      window.VerdantNative.launchMindfulPausePreview(
                        'YouTube',
                        vault.profile.pauseSeconds,
                        strictMode
                      );
                    } else {
                      notify('Native Mindful Pause overlay runs on Android.');
                    }
                  }}
                >
                  <Shield size={14} /> Test Pause
                </button>
              </div>

              <div className="row">
                <div className="row-body">
                  <div className="row-title">
                    <Lock size={14} color="var(--silk-gold)" /> Strict Mode Lock
                  </div>
                  <div className="row-sub">Hard-blocks guarded apps until your timer finishes.</div>
                </div>
                <button
                  type="button"
                  className={`switch ${strictMode ? 'on' : ''}`}
                  disabled={running && strictMode}
                  onClick={() => setStrictMode((v) => !v)}
                />
              </div>
            </section>

            <section className="card">
              <div className="card-head">
                <div>
                  <h2 className="card-title">Today&apos;s Momentum</h2>
                  <p className="card-sub">
                    {analytics.todayMins} / {vault.profile.dailyGoalMinutes} min goal
                  </p>
                </div>
                <span className="pill">{analytics.goalPct}%</span>
              </div>
              <div className="rail" style={{ marginBottom: '14px' }}>
                <div className="rail-fill" style={{ width: `${analytics.goalPct}%` }} />
              </div>
              <div className="grid-2">
                <div className="kpi">
                  <div className="kpi-label">Active Streak</div>
                  <div className="kpi-val" style={{ display: 'flex', alignItems: 'center', gap: '6px' }}>
                    {analytics.streak}d <Flame size={18} color="var(--silk-gold)" />
                  </div>
                </div>
                <div className="kpi">
                  <div className="kpi-label">Urges Resisted</div>
                  <div className="kpi-val">{analytics.resisted + resistedUrges}</div>
                </div>
              </div>
            </section>
          </>
        )}

        {/* BLOCKER TAB */}
        {tab === 'blocker' && (
          <>
            <section className="card card-highlight">
              <div className="card-head">
                <div>
                  <h2 className="card-title">Android Shield Permissions</h2>
                  <p className="card-sub">Required on Android to detect &amp; pause distracting apps.</p>
                </div>
                <span className={`pill ${perms.usageAccessGranted && perms.overlayGranted ? 'pill-sage' : ''}`}>
                  {perms.usageAccessGranted && perms.overlayGranted ? 'Active' : 'Setup Needed'}
                </span>
              </div>

              <div className="stack">
                <div className="row">
                  <div className="row-body">
                    <div className="row-title">Usage Access</div>
                    <div className="row-sub">Detects when a blocked app opens.</div>
                  </div>
                  <button
                    type="button"
                    className={`btn btn-sm ${perms.usageAccessGranted ? 'btn-ghost' : 'btn-gold'}`}
                    onClick={() => window.VerdantNative?.openUsageAccessSettings()}
                  >
                    {perms.usageAccessGranted ? 'Granted ✓' : 'Enable'}
                  </button>
                </div>

                <div className="row">
                  <div className="row-body">
                    <div className="row-title">Display Over Other Apps</div>
                    <div className="row-sub">Shows the Regain-style Mindful Pause screen.</div>
                  </div>
                  <button
                    type="button"
                    className={`btn btn-sm ${perms.overlayGranted ? 'btn-ghost' : 'btn-gold'}`}
                    onClick={() => window.VerdantNative?.openOverlaySettings()}
                  >
                    {perms.overlayGranted ? 'Granted ✓' : 'Enable'}
                  </button>
                </div>

                <div className="row">
                  <div className="row-body">
                    <div className="row-title">Reminder Notifications</div>
                    <div className="row-sub">Sends break, posture, and focus-complete alerts.</div>
                  </div>
                  <button
                    type="button"
                    className={`btn btn-sm ${perms.notificationsGranted ? 'btn-ghost' : 'btn-outline'}`}
                    onClick={() => window.VerdantNative?.requestNotificationPermission()}
                  >
                    {perms.notificationsGranted ? 'Granted ✓' : 'Allow'}
                  </button>
                </div>

                <div className="row">
                  <div className="row-body">
                    <div className="row-title">Unrestricted Background (Battery)</div>
                    <div className="row-sub">Prevents Android from pausing Verdant when minimized or closed.</div>
                  </div>
                  <button
                    type="button"
                    className={`btn btn-sm ${perms.batteryUnrestricted ? 'btn-ghost' : 'btn-gold'}`}
                    onClick={() => window.VerdantNative?.requestBatteryExemption()}
                  >
                    {perms.batteryUnrestricted ? 'Unrestricted ✓' : 'Allow'}
                  </button>
                </div>
              </div>
            </section>

            {installedApps.length > 0 && (
              <section className="card">
                <div className="card-head">
                  <div>
                    <h2 className="card-title">Pick Installed Android Apps</h2>
                    <p className="card-sub">Tap any installed app on this phone to guard it.</p>
                  </div>
                </div>
                <input
                  className="input"
                  placeholder="Search installed apps (YouTube, Instagram...)"
                  value={appSearch}
                  onChange={(e) => setAppSearch(e.target.value)}
                  style={{ marginBottom: '10px' }}
                />
                <div className="stack" style={{ maxHeight: '210px', overflowY: 'auto' }}>
                  {filteredApps.map((app) => {
                    const guarded = vault.blockedItems.some((b) => b.identifier === app.packageName);
                    return (
                      <div key={app.packageName} className="row">
                        <div className="row-body">
                          <div className="row-title">{app.label}</div>
                          <div className="row-sub">{app.packageName}</div>
                        </div>
                        <button
                          type="button"
                          className={`btn btn-sm ${guarded ? 'btn-ghost' : 'btn-outline'}`}
                          disabled={guarded}
                          onClick={() => quickAddInstalledApp(app)}
                        >
                          {guarded ? 'Guarded ✓' : '+ Guard'}
                        </button>
                      </div>
                    );
                  })}
                </div>
              </section>
            )}

            <section className="card">
              <div className="card-head">
                <div>
                  <h2 className="card-title">Add App Package or Website</h2>
                  <p className="card-sub">Configure mindful pause, hard block, or daily limit.</p>
                </div>
              </div>
              <form onSubmit={addBlockedRule} className="stack">
                <div>
                  <label className="label">App Package or Domain</label>
                  <input
                    className="input"
                    placeholder="com.instagram.android or youtube.com"
                    value={newRuleId}
                    onChange={(e) => setNewRuleId(e.target.value)}
                    required
                  />
                </div>
                <div className="grid-2">
                  <div>
                    <label className="label">Label</label>
                    <input
                      className="input"
                      placeholder="Instagram"
                      value={newRuleLabel}
                      onChange={(e) => setNewRuleLabel(e.target.value)}
                    />
                  </div>
                  <div>
                    <label className="label">Mode</label>
                    <select
                      className="select"
                      value={newRuleMode}
                      onChange={(e) => setNewRuleMode(e.target.value as BlockMode)}
                    >
                      <option value="mindful_pause">Mindful Pause</option>
                      <option value="hard_block">Hard Block</option>
                      <option value="daily_limit">Daily Limit</option>
                    </select>
                  </div>
                </div>
                <div className="grid-2">
                  <div>
                    <label className="label">Daily Limit (m)</label>
                    <input
                      type="number"
                      min={0}
                      max={480}
                      className="input"
                      value={newRuleLimit}
                      onChange={(e) => setNewRuleLimit(Number(e.target.value))}
                    />
                  </div>
                  <div className="row" style={{ marginTop: '18px' }}>
                    <span style={{ fontSize: '0.8rem', fontWeight: 600 }}>Strict Lock</span>
                    <button
                      type="button"
                      className={`switch ${newRuleStrict ? 'on' : ''}`}
                      onClick={() => setNewRuleStrict((v) => !v)}
                    />
                  </div>
                </div>
                <button type="submit" className="btn btn-gold btn-full">
                  <Plus size={16} /> Add Guard Rule
                </button>
              </form>
            </section>

            <section className="card">
              <div className="card-head">
                <div>
                  <h2 className="card-title">Guarded Apps &amp; Sites</h2>
                  <p className="card-sub">
                    {vault.blockedItems.filter((b) => b.enabled).length} active rules
                  </p>
                </div>
              </div>
              <div className="stack">
                {vault.blockedItems.map((item) => (
                  <div key={item.id} className="row">
                    <div className="row-body">
                      <div className="row-title">
                        {item.label}
                        <span className="pill">
                          {item.mode === 'mindful_pause'
                            ? 'Pause'
                            : item.mode === 'hard_block'
                              ? 'Hard Block'
                              : `${item.dailyLimitMinutes}m`}
                        </span>
                        {item.strictLocked && <span className="pill pill-terracotta">Strict</span>}
                      </div>
                      <div className="row-sub">{item.identifier}</div>
                    </div>
                    <button
                      type="button"
                      className={`switch ${item.enabled ? 'on' : ''}`}
                      onClick={() =>
                        updateVault((prev) => ({
                          ...prev,
                          blockedItems: prev.blockedItems.map((b) =>
                            b.id === item.id ? { ...b, enabled: !b.enabled } : b
                          ),
                        }))
                      }
                    />
                    <button
                      type="button"
                      className="btn btn-ghost btn-sm"
                      onClick={() =>
                        updateVault((prev) => ({
                          ...prev,
                          blockedItems: prev.blockedItems.filter((b) => b.id !== item.id),
                        }))
                      }
                    >
                      <Trash2 size={14} />
                    </button>
                  </div>
                ))}
              </div>
            </section>
          </>
        )}

        {/* SCHEDULED BLOCKS TAB */}
        {tab === 'blocks' && (
          <>
            <section className="card card-highlight">
              <div className="card-head">
                <div>
                  <h2 className="card-title">Create Scheduled Block</h2>
                  <p className="card-sub">Automatically engages your Android shield during set hours.</p>
                </div>
              </div>
              <form onSubmit={addFocusBlock} className="stack">
                <div>
                  <label className="label">Block Name</label>
                  <input
                    className="input"
                    placeholder="Morning Deep Study"
                    value={blkTitle}
                    onChange={(e) => setBlkTitle(e.target.value)}
                    required
                  />
                </div>
                <div className="grid-2">
                  <div>
                    <label className="label">Start</label>
                    <input
                      type="time"
                      className="input"
                      value={blkStart}
                      onChange={(e) => setBlkStart(e.target.value)}
                    />
                  </div>
                  <div>
                    <label className="label">End</label>
                    <input
                      type="time"
                      className="input"
                      value={blkEnd}
                      onChange={(e) => setBlkEnd(e.target.value)}
                    />
                  </div>
                </div>
                <div>
                  <label className="label">Repeat Days</label>
                  <div className="day-chips">
                    {ALL_DAYS.map((d) => (
                      <button
                        key={d}
                        type="button"
                        className={`day-chip ${blkDays.includes(d) ? 'on' : ''}`}
                        onClick={() =>
                          setBlkDays((prev) =>
                            prev.includes(d) ? prev.filter((x) => x !== d) : [...prev, d]
                          )
                        }
                      >
                        {d}
                      </button>
                    ))}
                  </div>
                </div>
                <div className="row">
                  <div className="row-body">
                    <div className="row-title">Strict Mode</div>
                    <div className="row-sub">No 5-minute passes during this block.</div>
                  </div>
                  <button
                    type="button"
                    className={`switch ${blkStrict ? 'on' : ''}`}
                    onClick={() => setBlkStrict((v) => !v)}
                  />
                </div>
                <button type="submit" className="btn btn-gold btn-full">
                  <Plus size={16} /> Save Focus Block
                </button>
              </form>
            </section>

            <section className="card">
              <div className="card-head">
                <h2 className="card-title">Recurring Schedules</h2>
                <span className="pill">{vault.focusBlocks.length}</span>
              </div>
              <div className="stack">
                {vault.focusBlocks.map((b) => (
                  <div key={b.id} className="row">
                    <div className="row-body">
                      <div className="row-title">
                        {b.title}
                        <span className="pill">
                          {b.startTime}–{b.endTime}
                        </span>
                        {b.strictMode && <span className="pill pill-terracotta">Strict</span>}
                      </div>
                      <div className="row-sub">{b.days.join(' · ')}</div>
                    </div>
                    <button
                      type="button"
                      className={`switch ${b.enabled ? 'on' : ''}`}
                      onClick={() =>
                        updateVault((prev) => ({
                          ...prev,
                          focusBlocks: prev.focusBlocks.map((x) =>
                            x.id === b.id ? { ...x, enabled: !x.enabled } : x
                          ),
                        }))
                      }
                    />
                    <button
                      type="button"
                      className="btn btn-ghost btn-sm"
                      onClick={() =>
                        updateVault((prev) => ({
                          ...prev,
                          focusBlocks: prev.focusBlocks.filter((x) => x.id !== b.id),
                        }))
                      }
                    >
                      <Trash2 size={14} />
                    </button>
                  </div>
                ))}
              </div>
            </section>
          </>
        )}

        {/* REMINDERS / NUDGES TAB */}
        {tab === 'nudges' && (
          <>
            <section className="card card-highlight">
              <div className="card-head">
                <div>
                  <h2 className="card-title">Mindful Friction Tuning</h2>
                  <p className="card-sub">Adjust pause breath countdown &amp; doomscroll alerts.</p>
                </div>
              </div>
              <div className="stack">
                <div className="row" style={{ flexDirection: 'column', alignItems: 'stretch' }}>
                  <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: '0.84rem' }}>
                    <span>Mindful Pause Breath</span>
                    <strong style={{ color: 'var(--silk-gold-bright)' }}>
                      {vault.profile.pauseSeconds}s
                    </strong>
                  </div>
                  <input
                    type="range"
                    min={5}
                    max={60}
                    className="range"
                    value={vault.profile.pauseSeconds}
                    onChange={(e) =>
                      updateVault((prev) => ({
                        ...prev,
                        profile: { ...prev.profile, pauseSeconds: Number(e.target.value) },
                      }))
                    }
                  />
                </div>
                <div className="row" style={{ flexDirection: 'column', alignItems: 'stretch' }}>
                  <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: '0.84rem' }}>
                    <span>Doomscroll Alert Interval</span>
                    <strong style={{ color: 'var(--silk-gold-bright)' }}>
                      Every {vault.profile.doomscrollAlertMinutes}m
                    </strong>
                  </div>
                  <input
                    type="range"
                    min={5}
                    max={90}
                    step={5}
                    className="range"
                    value={vault.profile.doomscrollAlertMinutes}
                    onChange={(e) =>
                      updateVault((prev) => ({
                        ...prev,
                        profile: {
                          ...prev.profile,
                          doomscrollAlertMinutes: Number(e.target.value),
                        },
                      }))
                    }
                  />
                </div>
              </div>
            </section>

            <section className="card">
              <div className="card-head">
                <h2 className="card-title">Add Smart Reminder</h2>
              </div>
              <form onSubmit={addReminder} className="stack">
                <div>
                  <label className="label">Title</label>
                  <input
                    className="input"
                    placeholder="Stretch & Water Break"
                    value={remTitle}
                    onChange={(e) => setRemTitle(e.target.value)}
                    required
                  />
                </div>
                <div className="grid-2">
                  <div>
                    <label className="label">Kind</label>
                    <select
                      className="select"
                      value={remKind}
                      onChange={(e) => setRemKind(e.target.value as ReminderKind)}
                    >
                      <option value="break">Eye &amp; Break</option>
                      <option value="posture">Posture</option>
                      <option value="hydration">Hydration</option>
                      <option value="doomscroll">Doomscroll</option>
                      <option value="custom">Custom</option>
                    </select>
                  </div>
                  <div>
                    <label className="label">Every (min)</label>
                    <input
                      type="number"
                      min={5}
                      max={480}
                      className="input"
                      value={remInterval}
                      onChange={(e) => setRemInterval(Number(e.target.value))}
                    />
                  </div>
                </div>
                <div>
                  <label className="label">Message</label>
                  <input
                    className="input"
                    value={remMsg}
                    onChange={(e) => setRemMsg(e.target.value)}
                  />
                </div>
                <button type="submit" className="btn btn-gold btn-full">
                  <Plus size={16} /> Add Reminder
                </button>
              </form>
            </section>

            <section className="card">
              <div className="card-head">
                <h2 className="card-title">Active Nudges</h2>
                <span className="pill">{vault.reminders.filter((r) => r.enabled).length}</span>
              </div>
              <div className="stack">
                {vault.reminders.map((r) => (
                  <div key={r.id} className="row">
                    <div className="row-body">
                      <div className="row-title">
                        {r.title} <span className="pill">{r.intervalMinutes}m</span>
                      </div>
                      <div className="row-sub">{r.message}</div>
                    </div>
                    <button
                      type="button"
                      className="btn btn-ghost btn-sm"
                      onClick={() => {
                        playChime('nudge');
                        triggerNativeNotification(r.title, r.message);
                        notify(`${r.title}: ${r.message}`);
                      }}
                    >
                      <Sparkles size={14} />
                    </button>
                    <button
                      type="button"
                      className={`switch ${r.enabled ? 'on' : ''}`}
                      onClick={() =>
                        updateVault((prev) => ({
                          ...prev,
                          reminders: prev.reminders.map((x) =>
                            x.id === r.id ? { ...x, enabled: !x.enabled } : x
                          ),
                        }))
                      }
                    />
                    <button
                      type="button"
                      className="btn btn-ghost btn-sm"
                      onClick={() =>
                        updateVault((prev) => ({
                          ...prev,
                          reminders: prev.reminders.filter((x) => x.id !== r.id),
                        }))
                      }
                    >
                      <Trash2 size={14} />
                    </button>
                  </div>
                ))}
              </div>
            </section>
          </>
        )}

        {/* PROGRESS TAB */}
        {tab === 'progress' && (
          <>
            <div className="grid-2">
              <div className="kpi">
                <div className="kpi-label">Total Focused</div>
                <div className="kpi-val">{analytics.totalMins}m</div>
              </div>
              <div className="kpi">
                <div className="kpi-label">Streak</div>
                <div className="kpi-val">{analytics.streak} days</div>
              </div>
            </div>

            <section className="card card-highlight">
              <div className="card-head">
                <div>
                  <h2 className="card-title">Last 7 Days</h2>
                  <p className="card-sub">Stored locally &amp; backed up only to your Google Drive</p>
                </div>
              </div>
              <div className="chart">
                {analytics.last7.map((d) => {
                  const max = Math.max(
                    vault.profile.dailyGoalMinutes,
                    ...analytics.last7.map((x) => x.minutes),
                    30
                  );
                  const pct = Math.round((d.minutes / max) * 100);
                  return (
                    <div key={d.dateKey} className="chart-col">
                      <span className="chart-num">{d.minutes > 0 ? `${d.minutes}m` : '–'}</span>
                      <div className="chart-track">
                        <div className="chart-bar" style={{ height: `${Math.max(4, pct)}%` }} />
                      </div>
                      <span className="chart-day">{d.shortLabel}</span>
                    </div>
                  );
                })}
              </div>
            </section>

            <section className="card">
              <div className="card-head">
                <h2 className="card-title">Daily Focus Target</h2>
                <span className="pill">{vault.profile.dailyGoalMinutes}m</span>
              </div>
              <input
                type="range"
                min={30}
                max={480}
                step={15}
                className="range"
                value={vault.profile.dailyGoalMinutes}
                onChange={(e) =>
                  updateVault((prev) => ({
                    ...prev,
                    profile: { ...prev.profile, dailyGoalMinutes: Number(e.target.value) },
                  }))
                }
              />
            </section>

            <section className="card">
              <div className="card-head">
                <h2 className="card-title">Session Journal</h2>
                <span className="pill">{vault.focusSessions.length}</span>
              </div>
              {vault.focusSessions.length === 0 ? (
                <p className="card-sub">Complete or log a focus session to record progress.</p>
              ) : (
                <div className="stack">
                  {vault.focusSessions.slice(0, 20).map((s) => (
                    <div key={s.id} className="row">
                      <div className="row-body">
                        <div className="row-title">
                          {s.title}
                          <span className="pill pill-sage">{s.completedMinutes}m</span>
                        </div>
                        <div className="row-sub">
                          {s.dateKey} · {s.mode.replace('_', ' ')}
                          {s.strictMode ? ' · strict' : ''}
                        </div>
                      </div>
                      <button
                        type="button"
                        className="btn btn-ghost btn-sm"
                        onClick={() =>
                          updateVault((prev) => ({
                            ...prev,
                            focusSessions: prev.focusSessions.filter((x) => x.id !== s.id),
                          }))
                        }
                      >
                        <Trash2 size={14} />
                      </button>
                    </div>
                  ))}
                </div>
              )}
            </section>
          </>
        )}

        {/* GOOGLE DRIVE VAULT TAB (100% ZERO THIRD-PARTY SERVERS) */}
        {tab === 'drive' && (
          <>
            <section className="card card-highlight">
              <div className="card-head">
                <div>
                  <h2 className="card-title">Zero-Server Private Vault</h2>
                  <p className="card-sub">
                    All data stays offline on this phone and syncs directly to your own Google Drive — never to any third-party server or external database.
                  </p>
                </div>
                <FolderLock size={20} color="var(--silk-gold)" />
              </div>

              <div className="row" style={{ marginBottom: '12px' }}>
                <div className="row-body">
                  <div className="row-title">Vault Profile Label</div>
                  <input
                    className="input"
                    style={{ marginTop: '6px' }}
                    value={vault.profile.displayName}
                    maxLength={60}
                    onChange={(e) =>
                      updateVault((prev) => ({
                        ...prev,
                        profile: { ...prev.profile, displayName: e.target.value },
                      }))
                    }
                  />
                </div>
              </div>

              <div className="row">
                <div className="row-body">
                  <div className="row-title">Local On-Device Vault</div>
                  <div className="row-sub">{vaultSummaryCounts}</div>
                </div>
                <span className="pill pill-sage">Offline Saved</span>
              </div>
            </section>

            {/* Method 1: Native Android Google Drive Vault (Instant, Zero API Keys) */}
            <section className="card">
              <div className="card-head">
                <div>
                  <h2 className="card-title">1. Android Google Drive File</h2>
                  <p className="card-sub">
                    Recommended · Uses Android&apos;s built-in Google Drive picker directly with zero API keys or external servers.
                  </p>
                </div>
                <span className={`pill ${driveStatus.safLinked ? 'pill-sage' : ''}`}>
                  {driveStatus.safLinked ? 'Linked' : 'Not Linked'}
                </span>
              </div>

              {!driveStatus.safLinked ? (
                <div className="stack">
                  <button
                    type="button"
                    className="btn btn-gold btn-full"
                    onClick={() => window.VerdantNative?.linkSafDriveFileCreate()}
                  >
                    <Upload size={16} /> Create Vault File in Google Drive
                  </button>
                  <button
                    type="button"
                    className="btn btn-outline btn-full"
                    onClick={() => window.VerdantNative?.linkSafDriveFileOpen()}
                  >
                    <Download size={16} /> Open Existing Vault from Google Drive
                  </button>
                </div>
              ) : (
                <div className="stack">
                  <div className="row">
                    <div className="row-body">
                      <div className="row-title">{driveStatus.safFileName || 'verdant-focus-vault.json'}</div>
                      <div className="row-sub">
                        {driveStatus.safLastSyncedAt
                          ? `Last synced ${new Date(driveStatus.safLastSyncedAt).toLocaleString()}`
                          : 'Linked directly to your Google Drive file'}
                      </div>
                    </div>
                  </div>
                  <div className="grid-2">
                    <button
                      type="button"
                      className="btn btn-gold"
                      onClick={() =>
                        setConfirmDialog({
                          title: 'Save Vault to Google Drive',
                          actionLabel: 'Save to Google Drive',
                          target: driveStatus.safFileName || 'verdant-focus-vault.json',
                          summary: `This will write ${vaultSummaryCounts} directly to your linked Google Drive file.`,
                          onConfirm: () => {
                            const res = window.VerdantNative?.pushVaultToSafDrive();
                            setDriveStatus(getDriveSyncStatus());
                            notify(res || 'Saved vault directly to Google Drive.');
                          },
                        })
                      }
                    >
                      <Upload size={15} /> Save to Drive
                    </button>
                    <button
                      type="button"
                      className="btn btn-outline"
                      onClick={() =>
                        setConfirmDialog({
                          title: 'Restore from Google Drive',
                          actionLabel: 'Restore Vault',
                          target: driveStatus.safFileName || 'verdant-focus-vault.json',
                          summary:
                            'This will replace your current on-device vault with the latest backup stored in your linked Google Drive file.',
                          onConfirm: () => {
                            const res = window.VerdantNative?.pullVaultFromSafDrive();
                            setVault(loadLocalVault());
                            setDriveStatus(getDriveSyncStatus());
                            notify(res || 'Restored vault from Google Drive.');
                          },
                        })
                      }
                    >
                      <RefreshCw size={15} /> Restore
                    </button>
                  </div>
                  <button
                    type="button"
                    className="btn btn-ghost btn-sm"
                    onClick={() => {
                      window.VerdantNative?.unlinkSafDriveFile();
                      setDriveStatus(getDriveSyncStatus());
                      notify('Unlinked Google Drive file. Local data kept safely.');
                    }}
                  >
                    Unlink Drive File
                  </button>
                </div>
              )}
            </section>

            {/* Method 2: Direct Google Drive API v3 OAuth 2.0 PKCE */}
            <section className="card">
              <div className="card-head">
                <div>
                  <h2 className="card-title">2. Direct Google Drive API Sync</h2>
                  <p className="card-sub">
                    Optional · Direct OAuth 2.0 PKCE (`drive.file` scope) straight from your phone to Google Drive REST API v3. Token kept in memory only.
                  </p>
                </div>
                <span className={`pill ${driveStatus.oauthConnected ? 'pill-sage' : ''}`}>
                  {driveStatus.oauthConnected ? 'Connected' : 'Disconnected'}
                </span>
              </div>

              <div className="stack">
                <div>
                  <label className="label">Your Google OAuth Client ID (Android / Desktop PKCE)</label>
                  <div style={{ display: 'flex', gap: '8px' }}>
                    <input
                      className="input"
                      placeholder="123456-xxxx.apps.googleusercontent.com"
                      value={clientIdDraft}
                      onChange={(e) => setClientIdDraft(e.target.value)}
                    />
                    <button
                      type="button"
                      className="btn btn-outline btn-sm"
                      onClick={() => {
                        window.VerdantNative?.saveOAuthClientId(clientIdDraft.trim());
                        setDriveStatus(getDriveSyncStatus());
                        notify('Saved OAuth Client ID locally.');
                      }}
                    >
                      Save
                    </button>
                  </div>
                </div>

                {!driveStatus.oauthConnected ? (
                  <button
                    type="button"
                    className="gsi-material-button"
                    onClick={() => {
                      if (!clientIdDraft.trim()) {
                        notify('Enter your Google OAuth Client ID above first, or use Option 1 with zero setup.');
                        return;
                      }
                      window.VerdantNative?.saveOAuthClientId(clientIdDraft.trim());
                      window.VerdantNative?.startGoogleDriveOAuth();
                    }}
                  >
                    <svg width="18" height="18" viewBox="0 0 48 48" aria-hidden="true">
                      <path
                        fill="#EA4335"
                        d="M24 9.5c3.54 0 6.71 1.22 9.21 3.6l6.85-6.85C35.9 2.38 30.47 0 24 0 14.62 0 6.51 5.38 2.56 13.22l7.98 6.19C12.43 13.72 17.74 9.5 24 9.5z"
                      />
                      <path
                        fill="#4285F4"
                        d="M46.98 24.55c0-1.57-.15-3.09-.38-4.55H24v9.02h12.94c-.58 2.96-2.26 5.48-4.78 7.18l7.73 6c4.51-4.18 7.09-10.36 7.09-17.65z"
                      />
                      <path
                        fill="#FBBC05"
                        d="M10.53 28.59c-.48-1.45-.76-2.99-.76-4.59s.27-3.14.76-4.59l-7.98-6.19C.92 16.46 0 20.12 0 24c0 3.88.92 7.54 2.56 10.78l7.97-6.19z"
                      />
                      <path
                        fill="#34A853"
                        d="M24 48c6.48 0 11.93-2.13 15.89-5.81l-7.73-6c-2.15 1.45-4.92 2.3-8.16 2.3-6.26 0-11.57-4.22-13.47-9.91l-7.98 6.19C6.51 42.62 14.62 48 24 48z"
                      />
                    </svg>
                    Connect Google Drive
                  </button>
                ) : (
                  <>
                    <div className="row">
                      <div className="row-body">
                        <div className="row-title">Google Drive API Connected</div>
                        <div className="row-sub">
                          {driveStatus.oauthLastSyncedAt
                            ? `Last synced ${new Date(driveStatus.oauthLastSyncedAt).toLocaleString()}`
                            : 'Ready to sync verdant-focus-vault.json'}
                        </div>
                      </div>
                    </div>
                    <div className="grid-2">
                      <button
                        type="button"
                        className="btn btn-gold"
                        onClick={() =>
                          setConfirmDialog({
                            title: 'Upload Vault to Google Drive',
                            actionLabel: 'Upload Backup',
                            target: 'verdant-focus-vault.json (Google Drive)',
                            summary: `Upload ${vaultSummaryCounts} directly to your Google Drive via Drive API v3.`,
                            onConfirm: () => window.VerdantNative?.pushVaultToGoogleDriveApi(),
                          })
                        }
                      >
                        <Cloud size={15} /> Sync Up
                      </button>
                      <button
                        type="button"
                        className="btn btn-outline"
                        onClick={() =>
                          setConfirmDialog({
                            title: 'Restore Vault from Google Drive',
                            actionLabel: 'Restore Backup',
                            target: 'verdant-focus-vault.json (Google Drive)',
                            summary:
                              'Download verdant-focus-vault.json from your Google Drive and replace your local vault.',
                            onConfirm: () => window.VerdantNative?.pullVaultFromGoogleDriveApi(),
                          })
                        }
                      >
                        <Download size={15} /> Restore
                      </button>
                    </div>
                    <button
                      type="button"
                      className="btn btn-ghost btn-sm"
                      onClick={() => {
                        window.VerdantNative?.disconnectGoogleDriveOAuth();
                        setDriveStatus(getDriveSyncStatus());
                        notify('Disconnected Google Drive session token.');
                      }}
                    >
                      Disconnect Drive Session
                    </button>
                  </>
                )}
              </div>
            </section>
          </>
        )}
      </main>

      {/* Bottom Tab Navigation */}
      <nav className="bottom-nav" aria-label="Primary tabs">
        {[
          { id: 'focus' as const, label: 'Focus', icon: Timer },
          { id: 'blocker' as const, label: 'Blocker', icon: Shield },
          { id: 'blocks' as const, label: 'Blocks', icon: CalendarClock },
          { id: 'nudges' as const, label: 'Nudges', icon: Bell },
          { id: 'progress' as const, label: 'Stats', icon: BarChart3 },
          { id: 'drive' as const, label: 'Drive', icon: HardDrive },
        ].map((item) => {
          const Icon = item.icon;
          return (
            <button
              key={item.id}
              type="button"
              className={`nav-btn ${tab === item.id ? 'active' : ''}`}
              onClick={() => setTab(item.id)}
            >
              <Icon size={20} />
              <span>{item.label}</span>
            </button>
          );
        })}
      </nav>

      {/* Confirmation Modal for Google Drive Mutations */}
      {confirmDialog && (
        <div className="modal-backdrop" role="dialog" aria-modal="true" aria-labelledby="confirm-title">
          <div className="modal-card">
            <h2 id="confirm-title" style={{ fontSize: '1.3rem', marginBottom: '8px' }}>
              {confirmDialog.title}
            </h2>
            <p style={{ fontSize: '0.8rem', color: 'var(--silk-gold-bright)', marginBottom: '8px' }}>
              Target: {confirmDialog.target}
            </p>
            <p style={{ fontSize: '0.86rem', color: 'var(--ivory-soft)', marginBottom: '20px' }}>
              {confirmDialog.summary}
            </p>
            <div className="grid-2">
              <button
                type="button"
                className="btn btn-ghost"
                onClick={() => setConfirmDialog(null)}
              >
                Cancel
              </button>
              <button
                type="button"
                className="btn btn-gold"
                onClick={() => {
                  const fn = confirmDialog.onConfirm;
                  setConfirmDialog(null);
                  fn();
                }}
              >
                {confirmDialog.actionLabel}
              </button>
            </div>
          </div>
        </div>
      )}

      {toast && (
        <div className="toast" role="status">
          <span>{toast}</span>
          <button
            type="button"
            className="btn btn-ghost btn-sm"
            style={{ padding: '4px' }}
            onClick={() => setToast(null)}
          >
            <X size={14} />
          </button>
        </div>
      )}
    </div>
  );
}

export default App;
