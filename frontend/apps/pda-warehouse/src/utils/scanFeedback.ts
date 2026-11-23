/**
 * PDA 扫码反馈：提示音 + 震动。
 *
 * 仓库环境噪音大、屏幕常在手边而不在视野内，扫码结果只靠 Toast 看不清。
 * 这里用 WebAudio 现场合成短音（不依赖任何音频资源文件，PDA 离线也能用），
 * 并叠加 navigator.vibrate 触觉反馈；两者任一不可用都静默降级，绝不抛错。
 *
 * 浏览器策略：AudioContext 必须在用户手势（点击/按键）后创建或 resume，
 * 否则会停在 suspended 状态不出声。所以这里懒创建 + 每次播放前尝试 resume，
 * 并暴露 primeScanFeedback() 供页面在首次交互时预热。
 */

type AnyWindow = Window & {
  webkitAudioContext?: typeof AudioContext
  AudioContext?: typeof AudioContext
}

let audioCtx: AudioContext | null = null

/** 取（必要时创建）AudioContext；不支持的环境返回 null */
const getAudioContext = (): AudioContext | null => {
  if (audioCtx) return audioCtx
  if (typeof window === 'undefined') return null
  const w = window as AnyWindow
  const Ctor = w.AudioContext || w.webkitAudioContext
  if (!Ctor) return null
  try {
    audioCtx = new Ctor()
  } catch {
    audioCtx = null
  }
  return audioCtx
}

/** 在首个用户手势里调用，把 AudioContext 从 suspended 唤醒（无声、极短） */
export const primeScanFeedback = (): void => {
  const ctx = getAudioContext()
  if (!ctx) return
  if (ctx.state === 'suspended') {
    void ctx.resume().catch(() => {})
  }
}

interface BeepOptions {
  frequency: number
  duration: number
  /** 起始延迟（ms），连续两次「滴滴」时用 */
  delay?: number
  /** 音量峰值，默认 0.25；仓库噪杂环境不宜太轻 */
  gain?: number
}

/** 播放一段正弦短音；全程 try/catch，任何异常都不影响扫码流程 */
const beep = ({ frequency, duration, delay = 0, gain = 0.25 }: BeepOptions): void => {
  const ctx = getAudioContext()
  if (!ctx) return
  try {
    if (ctx.state === 'suspended') {
      // resume 是异步的，但创建与调度可以立即进行；resume 完成后会照常发声
      void ctx.resume().catch(() => {})
    }
    const startAt = ctx.currentTime + delay / 1000
    const stopAt = startAt + duration / 1000
    const osc = ctx.createOscillator()
    const env = ctx.createGain()

    osc.type = 'sine'
    osc.frequency.setValueAtTime(frequency, startAt)

    // 淡入淡出包络，避免爆音（PDA 小喇叭直切会有咔哒声）
    env.gain.setValueAtTime(0.0001, startAt)
    env.gain.exponentialRampToValueAtTime(gain, startAt + 0.012)
    env.gain.setValueAtTime(gain, Math.max(startAt + 0.012, stopAt - 0.02))
    env.gain.exponentialRampToValueAtTime(0.0001, stopAt)

    osc.connect(env)
    env.connect(ctx.destination)
    osc.start(startAt)
    osc.stop(stopAt + 0.02)
    // 播完断开，避免长时间作业累积节点
    osc.onended = () => {
      try {
        osc.disconnect()
        env.disconnect()
      } catch {
        /* ignore */
      }
    }
  } catch {
    /* 静默降级 */
  }
}

/** 震动；不支持的设备（iOS Safari / 桌面）直接跳过 */
const vibrate = (pattern: number | number[]): void => {
  try {
    if (typeof navigator !== 'undefined' && typeof navigator.vibrate === 'function') {
      navigator.vibrate(pattern)
    }
  } catch {
    /* 静默降级 */
  }
}

/**
 * 扫码成功：880Hz / 约 80ms 短促高音 + 单次短震。
 * 高频短音在噪杂环境里更容易被识别为「通过」。
 */
export const playScanSuccess = (): void => {
  beep({ frequency: 880, duration: 80, gain: 0.28 })
  vibrate([50])
}

/**
 * 扫码失败：220Hz / 约 250ms 低音 + 双次长震。
 * 低音 + 长震与成功音形成明显区分，不看屏幕也能判断。
 */
export const playScanError = (): void => {
  beep({ frequency: 220, duration: 250, gain: 0.32 })
  vibrate([100, 50, 100])
}

/** 供测试或特殊场景释放音频资源 */
export const disposeScanFeedback = (): void => {
  if (audioCtx) {
    try {
      void audioCtx.close().catch(() => {})
    } catch {
      /* ignore */
    }
    audioCtx = null
  }
}
