import { registerPlugin, type PluginListenerHandle } from '@capacitor/core';

export interface InstalledAppInfo {
  label: string;
  pkg: string;
}

export interface CaptureConfigInput {
  pkg?: string;
  capBand?: boolean;
  capPrivate?: boolean;
  capX?: number;
  capY?: number;
  capS?: number;
  capRx?: number;
  capRy?: number;
  capRw?: number;
  capBandPos?: number;
  includeRaw?: boolean;
  intervalMs?: number;
  autoLaunch?: boolean;
}

export interface CaptureFrameEvent {
  ok?: boolean;
  mode?: string;
  status?: string;
  width?: number;
  height?: number;
  squareWidthPx?: number;
  bandWidthPx?: number;
  bandHeightPx?: number;
  squareDataUrl?: string;
  bandDataUrl?: string;
  rawDataUrl?: string;
  message?: string;
}

export interface ScreenCapturePluginInterface {
  getInstalledApps(): Promise<{ apps: InstalledAppInfo[] }>;
  checkRoot(): Promise<{ granted: boolean; detail: string }>;
  getCaptureStatus(): Promise<{
    rootGranted: boolean;
    accessibilityEnabled: boolean;
    accessibilitySupported?: boolean;
    capturing: boolean;
    mode: string;
    vdDisplayId?: number;
    vdFlags?: number;
    vdState?: number;
    diag?: string;
  }>;
  openAccessibilitySettings(): Promise<{ opened: boolean }>;
  openAppInfoSettings(): Promise<{ opened: boolean }>;
  startCapture(opts: CaptureConfigInput): Promise<{
    started: boolean;
    needProjection?: boolean;
    needAccessibility?: boolean;
    accessibilityEnabled?: boolean;
    mode?: string;
    message?: string;
  }>;
  requestProjectionCapture(opts: CaptureConfigInput): Promise<{
    started: boolean;
    mode?: string;
    message?: string;
  }>;
  captureOnce(opts: CaptureConfigInput): Promise<CaptureFrameEvent>;
  updateConfig(opts: CaptureConfigInput): Promise<CaptureFrameEvent>;
  stopCapture(): Promise<{ stopped: boolean }>;
  addListener(
    eventName: 'captureFrame',
    listenerFunc: (event: CaptureFrameEvent) => void
  ): Promise<PluginListenerHandle>;
}

export const ScreenCapture = registerPlugin<ScreenCapturePluginInterface>('ScreenCapture');
