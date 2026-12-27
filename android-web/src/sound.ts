let audioCtx: AudioContext | null = null;

export function playChime(kind: 'start' | 'complete' | 'nudge' = 'nudge'): void {
  try {
    const Ctor =
      window.AudioContext ||
      (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
    if (!Ctor) return;
    if (!audioCtx) audioCtx = new Ctor();
    if (audioCtx.state === 'suspended') void audioCtx.resume();

    const now = audioCtx.currentTime;
    const freqs =
      kind === 'complete'
        ? [392, 493.88, 587.33, 783.99]
        : kind === 'start'
          ? [329.63, 440]
          : [523.25, 659.25];

    freqs.forEach((f, idx) => {
      if (!audioCtx) return;
      const osc = audioCtx.createOscillator();
      const gain = audioCtx.createGain();
      osc.type = 'sine';
      osc.frequency.setValueAtTime(f, now + idx * 0.13);
      gain.gain.setValueAtTime(0.0001, now + idx * 0.13);
      gain.gain.exponentialRampToValueAtTime(0.08, now + idx * 0.13 + 0.04);
      gain.gain.exponentialRampToValueAtTime(0.0001, now + idx * 0.13 + 0.55);
      osc.connect(gain);
      gain.connect(audioCtx.destination);
      osc.start(now + idx * 0.13);
      osc.stop(now + idx * 0.13 + 0.6);
    });
  } catch {
    // Ignore audio errors when muted
  }
}
