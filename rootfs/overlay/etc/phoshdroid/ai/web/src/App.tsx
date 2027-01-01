import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  AssistantRuntimeProvider,
  useExternalStoreRuntime,
  type AppendMessage,
  type ThreadMessageLike,
} from '@assistant-ui/react';
import {
  DEFAULT_CHAT_SETTINGS,
  type ChatRecord,
  type ChatSettings,
  type ChatSummary,
  type EngineState,
  type ModelsResponse,
  type StreamChatRequest,
  type ToolCardState,
  type ToolDecision,
  type UiMessage,
} from './lib/types.ts';
import {
  ApiError,
  createChat,
  deleteChat,
  fetchModels,
  fetchStatus,
  followRun,
  persistentRuns,
  getChat,
  listChats,
  patchChat,
  stopAgentRun,
  streamChatTurn,
  submitAgentDecision,
  warmAgentPrefix,
} from './lib/api.ts';
import {
  buildTimelineFromServerMessages,
  createLiveTurnState,
  reduceLiveTurn,
  type LiveTurnState,
} from './lib/timeline.ts';
import {
  applyToolDecisionAccepted,
  applyToolDecisionFailed,
  markToolDecisionPending,
} from './lib/toolState.ts';
import {
  buildJsonExport,
  buildMarkdownExport,
  copyToClipboard,
  slugifyFilename,
  triggerFileDownload,
} from './lib/export.ts';
import {
  applyTheme,
  prefersDarkScheme,
  readThemeChoice,
  resolveTheme,
  writeThemeChoice,
  type Theme,
  type ThemeChoice,
} from './lib/theme.ts';
import {
  readSidebarPref,
  readVoicePrefs,
  writeSidebarPref,
  writeVoicePrefs,
  type VoicePrefs,
} from './lib/storage.ts';
import {
  IDLE_VOICE_STATE,
  consumeVoicePrompt,
  isVoiceAvailable,
  setVoiceWorking,
  startListening,
  stopListening,
  stopSpeaking,
  subscribeVoice,
  voiceErrorMessage,
  type VoiceEvent,
  type VoiceUiState,
} from './lib/voice.ts';
import {
  beginDrawerGesture,
  drawerDragOffsetPx,
  drawerDragProgress,
  finishDrawerGesture,
  isInsideEditableTarget,
  isInsideHorizontalScroller,
  updateDrawerGesture,
  type DrawerGestureState,
} from './lib/drawerGesture.ts';
import { prefersReducedMotion } from './lib/motion.ts';
import { Sidebar } from './components/Sidebar.tsx';
import { HeaderBar } from './components/HeaderBar.tsx';
import { AutoRunBanner } from './components/AutoRunBanner.tsx';
import { ChatThread, ThreadCallbacksContext } from './components/ChatThread.tsx';
import { SettingsDialog } from './components/SettingsDialog.tsx';

const NARROW_BREAKPOINT_PX = 900;
const INTERRUPTED = 'Agent interrupted. The last command’s outcome is unknown. Check your work before retrying.';

function checkIsNarrow(): boolean {
  return typeof window !== 'undefined' && window.innerWidth <= NARROW_BREAKPOINT_PX;
}

function extractAppendText(msg: AppendMessage): string {
  return msg.content
    .filter((p): p is { type: 'text'; text: string } => p.type === 'text')
    .map((p) => p.text)
    .join('\n')
    .trim();
}

function convertUiMessage(msg: UiMessage): ThreadMessageLike {
  if (msg.role === 'user') {
    return {
      id: msg.id,
      role: 'user',
      createdAt: msg.createdAt,
      content: [{ type: 'text', text: msg.userText ?? '' }],
      metadata: {
        custom: { serverIndex: msg.serverIndex },
      },
    };
  }

  const contentParts: Array<
    | { type: 'text'; text: string }
    | { type: 'data-notice'; id: string; data: { text: string } }
    | {
        type: 'tool-call';
        toolCallId: string;
        toolName: string;
        args: Record<string, string>;
        result?: Record<string, unknown>;
        isError?: boolean;
      }
  > = [];

  for (const part of msg.parts ?? []) {
    if (part.kind === 'text') {
      if (part.text.trim().length > 0) {
        contentParts.push({ type: 'text', text: part.text });
      }
    } else if (part.kind === 'notice') {
      contentParts.push({
        type: 'data-notice',
        id: part.id,
        data: { text: part.text },
      });
    } else if (part.kind === 'tool') {
      const t = part.tool;
      const args: Record<string, string> = { command: t.command };
      if (t.cwd) args.cwd = t.cwd;
      if (t.why) args.why = t.why;
      const isFinal =
        t.status === 'ok' ||
        t.status === 'error' ||
        t.status === 'denied' ||
        t.status === 'stopped';
      contentParts.push({
        type: 'tool-call',
        toolCallId: t.id,
        toolName: 'shell',
        args,
        result: isFinal
          ? {
              status: t.status,
              exitCode: t.exitCode,
              output: t.output,
              approval: t.approval,
            }
          : undefined,
        isError: t.status === 'error' || t.status === 'denied',
      });
    }
  }

  return {
    id: msg.id,
    role: 'assistant',
    createdAt: msg.createdAt,
    content: contentParts,
    status: msg.isStreaming
      ? { type: 'running' }
      : msg.truncated
        ? { type: 'incomplete', reason: 'cancelled' }
        : { type: 'complete', reason: 'stop' },
    metadata: {
      custom: {
        truncated: Boolean(msg.truncated),
      },
    },
  };
}

export const App: React.FC = () => {
  const [isNarrow, setIsNarrow] = useState<boolean>(checkIsNarrow);
  const [sidebarOpen, setSidebarOpen] = useState<boolean>(() => {
    const narrow = checkIsNarrow();
    return narrow ? false : readSidebarPref(true);
  });

  const [chats, setChats] = useState<ChatSummary[]>([]);
  const [activeChat, setActiveChat] = useState<ChatRecord | null>(null);
  const [resumeRun, setResumeRun] = useState<ChatRecord | null>(null);
  const [timeline, setTimeline] = useState<UiMessage[]>([]);
  const [draftSettings, setDraftSettings] = useState<ChatSettings>(DEFAULT_CHAT_SETTINGS);

  const [modelsData, setModelsData] = useState<ModelsResponse | null>(null);
  const [engineModel, setEngineModel] = useState<string | null>(null);
  const [engineOnline, setEngineOnline] = useState<boolean>(false);
  const [engineState, setEngineState] = useState<EngineState>('loading');
  const [selectedModel, setSelectedModel] = useState<string>('');

  const [settingsOpen, setSettingsOpen] = useState<boolean>(false);
  const [savingSettings, setSavingSettings] = useState<boolean>(false);
  const [disablingAutoRun, setDisablingAutoRun] = useState<boolean>(false);
  const [isStreaming, setIsStreaming] = useState<boolean>(false);
  // Whether this turn's answer is read aloud: true from turn start, so the thread can speak while
  // the answer streams and finish it at settle.
  const [speakAnswer, setSpeakAnswer] = useState<boolean>(false);
  const [bannerError, setBannerError] = useState<string | null>(null);
  const [chatQuery, setChatQuery] = useState<string>('');
  // Per-chat disclosure state for the working mask's `THINKING >` drawer: default collapsed,
  // kept in memory only (never written to localStorage).
  const [thinkingOpenByChat, setThinkingOpenByChat] = useState<Record<string, boolean>>({});

  // Voice: the bridge is injected by the host before the page loads, so one check at mount is the
  // honest answer for the whole session (a plain browser gets no controls at all).
  const [voiceAvailable] = useState<boolean>(() => isVoiceAvailable());
  const [voice, setVoice] = useState<VoiceUiState>(IDLE_VOICE_STATE);
  const [voicePrefs, setVoicePrefs] = useState<VoicePrefs>(readVoicePrefs);
  const [themeChoice, setThemeChoice] = useState<ThemeChoice>(readThemeChoice);
  const [systemDark, setSystemDark] = useState<boolean>(prefersDarkScheme);
  const theme = resolveTheme(themeChoice, systemDark);

  // The system preference only matters for `auto`; `<html data-theme>` is the single source the
  // CSS reads, so switching palettes is one attribute write and never a reload.
  useEffect(() => {
    if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') return;
    const query = window.matchMedia('(prefers-color-scheme: dark)');
    const update = () => setSystemDark(query.matches);
    query.addEventListener?.('change', update);
    return () => query.removeEventListener?.('change', update);
  }, []);

  useEffect(() => {
    applyTheme(theme);
  }, [theme]);

  const abortControllerRef = useRef<AbortController | null>(null);
  const activeRunIdRef = useRef<string | undefined>(undefined);
  const activeStreamChatIdRef = useRef<string | undefined>(undefined);
  const abortedByUserRef = useRef<boolean>(false);
  const liveTurnRef = useRef<LiveTurnState | null>(null);
  // Bumped whenever the visible conversation changes: a turn that settles afterwards must not
  // write its timeline over the chat the user just opened.
  const turnEpochRef = useRef<number>(0);
  const voiceSeqRef = useRef<number>(0);
  const voicePrefsRef = useRef<VoicePrefs>(voicePrefs);
  const isStreamingRef = useRef<boolean>(false);
  const lastPromptFromVoiceRef = useRef<boolean>(false);
  const sidebarOpenRef = useRef<boolean>(sidebarOpen);
  const drawerRef = useRef<HTMLElement | null>(null);
  const drawerGestureRef = useRef<DrawerGestureState | null>(null);
  const suppressNextClickRef = useRef<boolean>(false);
  const [drawerDrag, setDrawerDrag] = useState<{ offsetPx: number; scrimOpacity: number } | null>(
    null,
  );

  // Track narrow vs desktop viewport cleanly at 900px.
  useEffect(() => {
    const onResize = () => {
      const narrow = checkIsNarrow();
      setIsNarrow((prev) => {
        if (prev !== narrow) {
          setSidebarOpen(narrow ? false : readSidebarPref(true));
        }
        return narrow;
      });
    };
    window.addEventListener('resize', onResize);
    return () => window.removeEventListener('resize', onResize);
  }, []);

  useEffect(() => {
    voicePrefsRef.current = voicePrefs;
  }, [voicePrefs]);

  useEffect(() => {
    isStreamingRef.current = isStreaming;
  }, [isStreaming]);

  useEffect(() => {
    sidebarOpenRef.current = sidebarOpen;
  }, [sidebarOpen]);

  // Left-edge swipe opens the narrow drawer; the mirror leftward swipe closes it.
  // Pointer events work for both touch and the headless harness without stealing code/table
  // horizontal scroll or vertical scroll.
  useEffect(() => {
    if (!isNarrow) {
      drawerGestureRef.current = null;
      setDrawerDrag(null);
      return;
    }

    const drawerWidth = () =>
      drawerRef.current?.offsetWidth || Math.min(window.innerWidth * 0.88, 300);

    const onPointerDown = (e: PointerEvent) => {
      if (!e.isPrimary) return;
      if (e.pointerType === 'mouse' && e.button !== 0) return;
      const targetEl = e.target instanceof Element ? e.target : null;
      const inDrawerOrScrim = Boolean(
        targetEl && (targetEl.closest('.sidebar--drawer') || targetEl.closest('.scrim')),
      );
      const modalOpen = Boolean(document.querySelector('.dialog-backdrop'));
      const gesture = beginDrawerGesture({
        pointerId: e.pointerId,
        startX: e.clientX,
        startY: e.clientY,
        isNarrow: true,
        drawerOpen: sidebarOpenRef.current,
        modalOpen,
        inHorizontalScroller: isInsideHorizontalScroller(e.target),
        inEditableTarget: isInsideEditableTarget(e.target),
        inDrawerOrScrim,
      });
      drawerGestureRef.current = gesture;
      setDrawerDrag(null);
    };

    const onPointerMove = (e: PointerEvent) => {
      const cur = drawerGestureRef.current;
      if (!cur || cur.pointerId !== e.pointerId) return;
      const next = updateDrawerGesture(cur, e.clientX, e.clientY);
      drawerGestureRef.current = next;
      if (next.phase === 'cancelled') {
        drawerGestureRef.current = null;
        setDrawerDrag(null);
        return;
      }
      if (next.phase === 'dragging') {
        if (e.cancelable) e.preventDefault();
        if (cur.phase === 'armed') {
          window.getSelection?.()?.removeAllRanges();
        }
        if (!prefersReducedMotion()) {
          const w = drawerWidth();
          const offsetPx = drawerDragOffsetPx(next, w);
          if (offsetPx !== null) {
            setDrawerDrag({ offsetPx, scrimOpacity: drawerDragProgress(offsetPx, w) });
          }
        }
      }
    };

    const onDragStart = (e: DragEvent) => {
      if (drawerGestureRef.current) {
        e.preventDefault();
      }
    };

    const onPointerUp = (e: PointerEvent) => {
      const cur = drawerGestureRef.current;
      if (!cur || cur.pointerId !== e.pointerId) return;
      drawerGestureRef.current = null;
      setDrawerDrag(null);
      const outcome = finishDrawerGesture(cur, e.clientX, e.clientY);
      if (outcome.committed) {
        suppressNextClickRef.current = true;
        window.setTimeout(() => {
          suppressNextClickRef.current = false;
        }, 120);
        setSidebarOpen(outcome.nextOpen);
      }
    };

    const onClickCapture = (e: MouseEvent) => {
      if (!suppressNextClickRef.current) return;
      suppressNextClickRef.current = false;
      e.preventDefault();
      e.stopPropagation();
    };

    const onCancel = () => {
      if (!drawerGestureRef.current) return;
      drawerGestureRef.current = null;
      setDrawerDrag(null);
    };

    window.addEventListener('pointerdown', onPointerDown, { passive: true });
    window.addEventListener('pointermove', onPointerMove, { passive: false });
    window.addEventListener('pointerup', onPointerUp, { passive: true });
    window.addEventListener('pointercancel', onCancel, { passive: true });
    window.addEventListener('click', onClickCapture, true);
    window.addEventListener('dragstart', onDragStart);
    window.addEventListener('blur', onCancel);
    return () => {
      window.removeEventListener('pointerdown', onPointerDown);
      window.removeEventListener('pointermove', onPointerMove);
      window.removeEventListener('pointerup', onPointerUp);
      window.removeEventListener('pointercancel', onCancel);
      window.removeEventListener('click', onClickCapture, true);
      window.removeEventListener('dragstart', onDragStart);
      window.removeEventListener('blur', onCancel);
    };
  }, [isNarrow]);

  // One listener for the whole channel; voice.ts keeps the single window.__omdroidVoiceEmit.
  useEffect(
    () =>
      subscribeVoice((event: VoiceEvent) => {
        if (event.type === 'partial') {
          setVoice((prev) => ({ ...prev, partial: event.text ?? '' }));
          return;
        }
        if (event.type === 'final') {
          const text = (event.text ?? '').trim();
          voiceSeqRef.current += 1;
          setVoice((prev) => ({
            ...prev,
            listening: false,
            partial: '',
            final: text ? { text, seq: voiceSeqRef.current } : prev.final,
          }));
          return;
        }
        if (event.type === 'error') {
          setVoice((prev) => ({
            ...prev,
            listening: false,
            partial: '',
            error: voiceErrorMessage(event),
          }));
          return;
        }
        if (event.type === 'end') {
          setVoice((prev) => ({ ...prev, listening: false, partial: '' }));
          return;
        }
        if (event.type === 'speakStart') {
          setVoice((prev) => ({ ...prev, speaking: true }));
          return;
        }
        setVoice((prev) => ({ ...prev, speaking: false }));
      }),
    [],
  );

  // Hands-free: once a spoken answer has finished, the mic reopens by itself.
  const wasSpeakingRef = useRef<boolean>(false);
  useEffect(() => {
    const wasSpeaking = wasSpeakingRef.current;
    wasSpeakingRef.current = voice.speaking;
    if (!wasSpeaking || voice.speaking) return;
    if (!voicePrefs.handsFree || !voiceAvailable || isStreaming || voice.error) return;
    if (startListening()) {
      setVoice((prev) => ({ ...prev, listening: true, partial: '' }));
    }
  }, [voice.speaking, voice.error, voicePrefs.handsFree, voiceAvailable, isStreaming]);

  // Leaving the screen ends recognition, working tone, and speech; a backgrounded page goes quiet.
  useEffect(() => {
    const silence = () => {
      stopListening();
      stopSpeaking();
      setVoiceWorking(false);
      setVoice((prev) => ({ ...prev, listening: false, partial: '', speaking: false }));
    };
    const onVisibility = () => {
      if (document.visibilityState === 'hidden') silence();
    };
    window.addEventListener('pagehide', silence);
    document.addEventListener('visibilitychange', onVisibility);
    return () => {
      window.removeEventListener('pagehide', silence);
      document.removeEventListener('visibilitychange', onVisibility);
      silence();
    };
  }, []);

  const handleThemeChange = useCallback((next: Theme) => {
    setThemeChoice(next);
    writeThemeChoice(next);
  }, []);

  const handleToggleSidebar = useCallback(() => {
    setSidebarOpen((prev) => {
      const next = !prev;
      if (!checkIsNarrow()) {
        writeSidebarPref(next);
      }
      return next;
    });
  }, []);

  const refreshChatsList = useCallback(async (): Promise<ChatSummary[]> => {
    try {
      const items = await listChats();
      setChats(items);
      return items;
    } catch {
      return [];
    }
  }, []);

  const loadChatById = useCallback(async (chatId: string) => {
    const epoch = ++turnEpochRef.current;
    try {
      const record = await getChat(chatId);
      if (epoch !== turnEpochRef.current) return;
      setActiveChat(record);
      setResumeRun(persistentRuns && record.run?.state === 'active' ? record : null);
      setTimeline(buildTimelineFromServerMessages(record.id, record.messages));
      if (record.model) {
        setSelectedModel(record.model);
      }
      setBannerError(record.run?.state === 'interrupted'
        ? INTERRUPTED
        : record.run?.state === 'error' ? 'Agent stopped after an error. Check the last result.' : null);
    } catch (err) {
      if (epoch === turnEpochRef.current) setBannerError(err instanceof Error ? err.message : 'Failed to load conversation.');
    }
  }, []);

  const refreshStatusAndModels = useCallback(async () => {
    const [modelsRes, statusRes] = await Promise.allSettled([fetchModels(), fetchStatus()]);
    if (modelsRes.status === 'fulfilled') {
      const m = modelsRes.value;
      setModelsData(m);
      setEngineOnline(Boolean(m.engine_up) || m.engine_state === 'cold');
      setEngineState(m.engine_state ?? (m.engine_up ? 'warm' : 'offline'));
      if (m.active_model) {
        setEngineModel(m.active_model);
      }
      setSelectedModel((prev) => {
        if (prev) return prev;
        const installed = m.models.find((item) => item.installed);
        return installed?.id ?? m.active_model ?? m.models[0]?.id ?? '';
      });
    }
    if (statusRes.status === 'fulfilled') {
      // A cold engine still answers /api/status 200: the chat is usable, the next message reloads it.
      setEngineOnline(true);
      if (statusRes.value.engine_state) {
        setEngineState(statusRes.value.engine_state);
      }
      if (statusRes.value.model) {
        setEngineModel(statusRes.value.model);
      }
    } else if (modelsRes.status !== 'fulfilled') {
      setEngineOnline(false);
      setEngineState('offline');
    }
  }, []);

  // Initial load: chats, models, status, and unconditional agent-prefix warm-up.
  useEffect(() => {
    let cancelled = false;
    warmAgentPrefix();
    void (async () => {
      void refreshStatusAndModels();
      const chatItems = await listChats().catch(() => [] as ChatSummary[]);
      if (cancelled) return;
      setChats(chatItems);
      if (chatItems.length > 0) {
        await loadChatById(chatItems[0].id);
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [loadChatById, refreshStatusAndModels]);

  // Poll while the engine is loading or cold, and slowly while warm: the proxy releases an idle
  // engine after fifteen minutes and the status line has to follow it.
  useEffect(() => {
    const period = engineState === 'warm' ? 30000 : 4000;
    const timer = window.setInterval(() => {
      void refreshStatusAndModels();
    }, period);
    return () => window.clearInterval(timer);
  }, [engineState, refreshStatusAndModels]);

  const stopOngoingStream = useCallback(async () => {
    abortedByUserRef.current = true;
    stopListening();
    stopSpeaking();
    setVoiceWorking(false);
    setVoice((prev) =>
      prev.listening || prev.speaking ? { ...prev, listening: false, partial: '', speaking: false } : prev,
    );
    const runId = activeRunIdRef.current;
    const chatId = activeStreamChatIdRef.current ?? activeChat?.id;
    if (persistentRuns) {
      // If start is still in flight, onHeaders will stop this exact run when its ID arrives.
      if (runId) {
        try {
          await stopAgentRun({ run_id: runId });
        } catch {
          setBannerError('Stop could not be confirmed. The agent may still be running.');
        }
      }
      return;
    }
    if (abortControllerRef.current) {
      abortControllerRef.current.abort();
      abortControllerRef.current = null;
    }
    if (runId || chatId) {
      await stopAgentRun({ run_id: runId, chat_id: chatId });
    }
  }, [activeChat?.id]);

  const detach = useCallback(() => {
    abortControllerRef.current?.abort();
    abortControllerRef.current = null;
    activeRunIdRef.current = undefined;
    activeStreamChatIdRef.current = undefined;
    liveTurnRef.current = null;
    setResumeRun(null);
    setSpeakAnswer(false);
    setIsStreaming(false);
    setVoiceWorking(false);
  }, []);

  const handleNewChat = useCallback(async () => {
    const epoch = ++turnEpochRef.current;
    wasSpeakingRef.current = false;
    stopSpeaking();
    setVoice((prev) => (prev.speaking ? { ...prev, speaking: false } : prev));
    if (persistentRuns) detach();
    else if (isStreaming) await stopOngoingStream();
    try {
      const created = await createChat({
        system: draftSettings.system,
        temperature: draftSettings.temperature,
        max_tokens: draftSettings.max_tokens,
        seed: draftSettings.seed,
        model: selectedModel || undefined,
      });
      if (epoch !== turnEpochRef.current) return;
      setActiveChat(created);
      setTimeline([]);
      setBannerError(null);
      await refreshChatsList();
    } catch (err) {
      setBannerError(err instanceof Error ? err.message : 'Could not create chat.');
    }
  }, [detach, draftSettings, isStreaming, refreshChatsList, selectedModel, stopOngoingStream]);

  const handleSelectChat = useCallback(
    async (chatId: string) => {
      if (chatId === activeChat?.id) return;
      turnEpochRef.current += 1;
      wasSpeakingRef.current = false;
      stopSpeaking();
      setVoice((prev) => (prev.speaking ? { ...prev, speaking: false } : prev));
      if (persistentRuns) detach();
      else if (isStreaming) await stopOngoingStream();
      await loadChatById(chatId);
    },
    [activeChat?.id, detach, isStreaming, loadChatById, stopOngoingStream],
  );

  const handleRenameChat = useCallback(
    async (chatId: string, newTitle: string) => {
      const updated = await patchChat(chatId, { title: newTitle });
      if (activeChat?.id === chatId) {
        setActiveChat(updated);
      }
      await refreshChatsList();
    },
    [activeChat?.id, refreshChatsList],
  );

  const handleDeleteChat = useCallback(
    async (chatId: string) => {
      if (activeChat?.id === chatId) {
        if (persistentRuns && isStreaming) {
          setBannerError('Stop the agent before deleting this chat.');
          return;
        }
        turnEpochRef.current += 1;
        wasSpeakingRef.current = false;
        stopSpeaking();
        setVoice((prev) => (prev.speaking ? { ...prev, speaking: false } : prev));
      }
      if (isStreaming && activeChat?.id === chatId) {
        await stopOngoingStream();
      }
      try {
        await deleteChat(chatId);
      } catch (err) {
        setBannerError(err instanceof Error ? err.message : 'Could not delete chat.');
        return;
      }
      const remaining = await refreshChatsList();
      if (activeChat?.id === chatId) {
        if (remaining.length > 0) {
          await loadChatById(remaining[0].id);
        } else {
          setActiveChat(null);
          setTimeline([]);
        }
      }
    },
    [activeChat?.id, isStreaming, loadChatById, refreshChatsList, stopOngoingStream],
  );

  const currentSettings: ChatSettings = useMemo(() => {
    if (activeChat) {
      return {
        system: activeChat.system,
        temperature: activeChat.temperature,
        max_tokens: activeChat.max_tokens,
        seed: activeChat.seed,
      };
    }
    return draftSettings;
  }, [activeChat, draftSettings]);

  const hasInstalledModel = useMemo(
    () => (modelsData ? modelsData.models.some((model) => model.installed) : null),
    [modelsData],
  );

  const hasCustomSettings = useMemo(() => {
    return (
      currentSettings.system.trim() !== DEFAULT_CHAT_SETTINGS.system ||
      currentSettings.temperature !== DEFAULT_CHAT_SETTINGS.temperature ||
      currentSettings.max_tokens !== DEFAULT_CHAT_SETTINGS.max_tokens ||
      currentSettings.seed !== DEFAULT_CHAT_SETTINGS.seed
    );
  }, [currentSettings]);

  const handleSaveSettings = useCallback(
    async (next: ChatSettings) => {
      setSavingSettings(true);
      try {
        if (activeChat) {
          const updated = await patchChat(activeChat.id, next);
          setActiveChat(updated);
        } else {
          setDraftSettings(next);
        }
        setSettingsOpen(false);
        setBannerError(null);
      } catch (err) {
        setBannerError(err instanceof Error ? err.message : 'Could not save settings.');
      } finally {
        setSavingSettings(false);
      }
    },
    [activeChat],
  );

  const handleSelectModel = useCallback(
    async (modelId: string) => {
      setSelectedModel(modelId);
      if (activeChat) {
        try {
          const updated = await patchChat(activeChat.id, { model: modelId });
          setActiveChat(updated);
        } catch (err) {
          setBannerError(err instanceof Error ? err.message : 'Could not update model.');
        }
      }
    },
    [activeChat],
  );

  const handleDisableAutoRun = useCallback(async () => {
    if (!activeChat) return;
    setDisablingAutoRun(true);
    try {
      const updated = await patchChat(activeChat.id, { auto_run: false });
      setActiveChat(updated);
      await refreshChatsList();
    } catch (err) {
      setBannerError(err instanceof Error ? err.message : 'Could not turn off auto-run.');
    } finally {
      setDisablingAutoRun(false);
    }
  }, [activeChat, refreshChatsList]);

  const handleExportMarkdown = useCallback(() => {
    if (!activeChat) return;
    const filename = `${slugifyFilename(activeChat.title)}.md`;
    triggerFileDownload(filename, buildMarkdownExport(activeChat), 'text/markdown;charset=utf-8');
  }, [activeChat]);

  const handleExportJson = useCallback(() => {
    if (!activeChat) return;
    const filename = `${slugifyFilename(activeChat.title)}.json`;
    triggerFileDownload(filename, buildJsonExport(activeChat), 'application/json;charset=utf-8');
  }, [activeChat]);

  const handleCopyMarkdown = useCallback(
    async () => (activeChat ? copyToClipboard(buildMarkdownExport(activeChat)) : false),
    [activeChat],
  );

  const handleCopyJson = useCallback(
    async () => (activeChat ? copyToClipboard(buildJsonExport(activeChat)) : false),
    [activeChat],
  );

  const updateToolCardInTimeline = useCallback(
    (toolId: string, updater: (card: ToolCardState) => ToolCardState) => {
      setTimeline((prev) =>
        prev.map((msg) => {
          if (msg.role !== 'assistant' || !msg.parts) return msg;
          let changed = false;
          const nextParts = msg.parts.map((p) => {
            if (p.kind === 'tool' && p.id === toolId) {
              changed = true;
              return { ...p, tool: updater(p.tool) };
            }
            return p;
          });
          return changed ? { ...msg, parts: nextParts } : msg;
        }),
      );
      if (liveTurnRef.current) {
        const cur = liveTurnRef.current;
        const parts = cur.message.parts ?? [];
        const nextParts = parts.map((p) =>
          p.kind === 'tool' && p.id === toolId ? { ...p, tool: updater(p.tool) } : p,
        );
        liveTurnRef.current = {
          ...cur,
          message: { ...cur.message, parts: nextParts },
        };
      }
    },
    [],
  );

  const handleToolDecision = useCallback(
    async (toolId: string, decision: ToolDecision) => {
      updateToolCardInTimeline(toolId, markToolDecisionPending);
      try {
        const epoch = turnEpochRef.current;
        const res = await submitAgentDecision(toolId, decision, activeRunIdRef.current);
        if (epoch !== turnEpochRef.current) return;
        updateToolCardInTimeline(toolId, (card) => applyToolDecisionAccepted(card, decision));
        if (decision === 'auto') {
          setActiveChat((prev) => (prev ? { ...prev, auto_run: true } : prev));
          const targetChatId = res.chat_id ?? activeStreamChatIdRef.current ?? activeChat?.id;
          if (targetChatId) {
            setChats((prev) =>
              prev.map((c) => (c.id === targetChatId ? { ...c, auto_run: true } : c)),
            );
          }
        }
      } catch (err) {
        const status = err instanceof ApiError ? err.status : undefined;
        const msg =
          status === 404
            ? 'This approval request expired or is no longer active.'
            : err instanceof Error
              ? err.message
              : 'Could not send decision.';
        updateToolCardInTimeline(toolId, (card) => applyToolDecisionFailed(card, msg, status));
      }
    },
    [activeChat?.id, updateToolCardInTimeline],
  );

  const runStreamTurn = useCallback(
    async (opts: {
      prompt?: string;
      regenerate?: boolean;
      editIndex?: number;
      baseTimeline: UiMessage[];
      resume?: ChatRecord;
    }) => {
      if (abortControllerRef.current) return;
      setBannerError(null);
      // A new turn never keeps reading the previous answer out loud.
      stopSpeaking();
      const epoch = turnEpochRef.current;
      const speakTurn =
        !opts.resume && voiceAvailable && (voicePrefsRef.current.handsFree || lastPromptFromVoiceRef.current);
      setSpeakAnswer(speakTurn);
      let turnOk = true;

      const liveId = `live-${Date.now()}`;
      const initialLive = createLiveTurnState(liveId, Date.now());
      liveTurnRef.current = initialLive;
      abortedByUserRef.current = false;
      activeRunIdRef.current = opts.resume?.run?.run_id;
      activeStreamChatIdRef.current = opts.resume?.id ?? activeChat?.id;

      const controller = new AbortController();
      abortControllerRef.current = controller;
      setIsStreaming(true);
      if (!opts.resume) setVoiceWorking(true);

      const nextBase: UiMessage[] = [...opts.baseTimeline];
      if (!opts.regenerate && opts.prompt) {
        nextBase.push({
          id: `user-${Date.now()}`,
          role: 'user',
          createdAt: new Date(),
          serverIndex: opts.editIndex ?? activeChat?.messages.length ?? 0,
          userText: opts.prompt,
        });
      }
      setTimeline([...nextBase, initialLive.message]);

      const settings = currentSettings;
      const payload: StreamChatRequest = {
        agent: true,
        system: settings.system,
        temperature: settings.temperature,
        max_tokens: settings.max_tokens,
        seed: settings.seed,
      };
      if (activeChat?.id) payload.chat_id = activeChat.id;
      if (selectedModel) payload.model = selectedModel;
      if (opts.regenerate) {
        payload.regenerate = true;
      } else {
        payload.prompt = opts.prompt;
        if (opts.editIndex !== undefined) {
          payload.edit_index = opts.editIndex;
        }
      }

      const syncLiveMessage = (nextTurn: LiveTurnState) => {
        liveTurnRef.current = nextTurn;
        if (nextTurn.chatId) {
          activeStreamChatIdRef.current = nextTurn.chatId;
        }
        if (nextTurn.runId) {
          activeRunIdRef.current = nextTurn.runId;
        }
        if (nextTurn.autoRun) {
          setActiveChat((prev) =>
            prev && (!nextTurn.chatId || prev.id === nextTurn.chatId)
              ? { ...prev, auto_run: true }
              : prev,
          );
        }
        if (nextTurn.chatTitle && nextTurn.chatId) {
          setActiveChat((prev) =>
            prev && prev.id === nextTurn.chatId ? { ...prev, title: nextTurn.chatTitle! } : prev,
          );
        }
        setTimeline([...nextBase, nextTurn.message]);
      };

      try {
        if (persistentRuns && !payload.chat_id) {
          const created = await createChat();
          if (controller.signal.aborted || abortedByUserRef.current) return;
          setActiveChat(created);
          activeStreamChatIdRef.current = payload.chat_id = created.id;
          void refreshChatsList();
        }
        const stream = persistentRuns ? followRun : streamChatTurn;
        await stream(payload, controller.signal, {
          onReset: () => {
            liveTurnRef.current = createLiveTurnState(liveId, Date.now());
          },
          onHeaders: ({ chatId, runId }) => {
            if (turnEpochRef.current !== epoch) return;
            if (chatId) activeStreamChatIdRef.current = chatId;
            if (runId) activeRunIdRef.current = runId;
            if (persistentRuns && runId && abortedByUserRef.current) {
              void stopAgentRun({ run_id: runId }).catch(() =>
                setBannerError('Stop could not be confirmed. The agent may still be running.'),
              );
            }
          },
          onEvent: (ev) => {
            if (turnEpochRef.current !== epoch) return;
            const cur = liveTurnRef.current;
            if (!cur) return;
            const next = reduceLiveTurn(cur, ev, Date.now());
            syncLiveMessage(next);
          },
        }, opts.resume?.run?.run_id);
        setEngineOnline(true);
      } catch (err) {
        if (turnEpochRef.current !== epoch) return;
        turnOk = false;
        if (persistentRuns) {
          setBannerError(err instanceof ApiError ? err.message : 'Connection lost. Reopen this chat to check the run.');
        }
        const isAbort =
          abortedByUserRef.current ||
          (err instanceof DOMException && err.name === 'AbortError') ||
          (err instanceof Error && err.name === 'AbortError');
        const cur = liveTurnRef.current;
        if (isAbort && cur) {
          syncLiveMessage({
            ...cur,
            done: true,
            doneReason: 'aborted',
            message: {
              ...cur.message,
              truncated: true,
              isStreaming: false,
            },
          });
        } else {
          const errMsg = err instanceof Error ? err.message : 'Stream failed';
          if (cur) {
            syncLiveMessage({
              ...cur,
              done: true,
              doneReason: 'error',
              message: {
                ...cur.message,
                isStreaming: false,
                errorText: errMsg,
              },
            });
          } else {
            setBannerError(errMsg);
          }
        }
      } finally {
        if (persistentRuns && abortControllerRef.current !== controller) return;
        abortControllerRef.current = null;
        setIsStreaming(false);
        setVoiceWorking(false);

        const sameChat = turnEpochRef.current === epoch;
        const settledTurn = liveTurnRef.current;
        const settledOk =
          turnOk &&
          !abortedByUserRef.current &&
          !settledTurn?.message.errorText &&
          !settledTurn?.message.truncated &&
          settledTurn?.doneReason !== 'error' &&
          settledTurn?.doneReason !== 'aborted';
        if (speakTurn && !(settledOk && sameChat)) {
          // The answer speaks from ChatThread while it streams and finishes its own remainder at
          // settle. Only a failed or abandoned turn needs its queue killed here.
          stopSpeaking();
        }

        if (!sameChat) {
          // Another chat (or a new one) took the screen while this turn settled: its state owns
          // the timeline now, so this turn must not write anything else.
          liveTurnRef.current = null;
          activeRunIdRef.current = undefined;
          return;
        }

        if (settledTurn && settledTurn.message.isStreaming) {
          syncLiveMessage({
            ...settledTurn,
            done: true,
            message: { ...settledTurn.message, isStreaming: false },
          });
        }

        const resolvedChatId = activeStreamChatIdRef.current ?? activeChat?.id;
        if (resolvedChatId) {
          if (abortedByUserRef.current) {
            // Give the proxy a brief window to flush the truncated partial reply on disconnect.
            await new Promise((r) => window.setTimeout(r, 250));
          }
          try {
            const refreshed = await getChat(resolvedChatId);
            if (epoch !== turnEpochRef.current || abortControllerRef.current) return;
            if (refreshed.run?.state === 'interrupted') {
              setBannerError(INTERRUPTED);
            } else if (refreshed.run?.state === 'error') {
              setBannerError(settledTurn?.message.errorText ?? 'Agent stopped after an error. Check the last result.');
            }
            setActiveChat(refreshed);
            const refreshedTimeline = buildTimelineFromServerMessages(
              refreshed.id,
              refreshed.messages,
            );
            // Keep any live notices or errors visible if server does not persist notice events.
            const liveNotices = (liveTurnRef.current?.message.parts ?? []).filter(
              (p) => p.kind === 'notice',
            );
            if (
              liveNotices.length > 0 &&
              refreshedTimeline.length > 0 &&
              refreshedTimeline[refreshedTimeline.length - 1].role === 'assistant'
            ) {
              const last = refreshedTimeline[refreshedTimeline.length - 1];
              const existingNoticeTexts = new Set(
                (last.parts ?? [])
                  .filter((p) => p.kind === 'notice')
                  .map((p) => (p.kind === 'notice' ? p.text : '')),
              );
              const missing = liveNotices.filter(
                (p) => p.kind === 'notice' && !existingNoticeTexts.has(p.text),
              );
              if (missing.length > 0) {
                refreshedTimeline[refreshedTimeline.length - 1] = {
                  ...last,
                  parts: [...missing, ...(last.parts ?? [])],
                };
              }
            }
            // If aborted and server hasn't persisted the assistant turn yet, keep local truncated view.
            const lastRefreshed = refreshedTimeline[refreshedTimeline.length - 1];
            if (
              abortedByUserRef.current &&
              liveTurnRef.current &&
              (!lastRefreshed || lastRefreshed.role !== 'assistant')
            ) {
              setTimeline([...refreshedTimeline, liveTurnRef.current.message]);
            } else {
              setTimeline(refreshedTimeline);
            }
          } catch {
            // Keep live rendered timeline if refresh fails.
          }
          await refreshChatsList();
        }
        if (epoch !== turnEpochRef.current || abortControllerRef.current) return;
        liveTurnRef.current = null;
        activeRunIdRef.current = undefined;
      }
    },
    [activeChat, currentSettings, refreshChatsList, selectedModel, voiceAvailable],
  );

  useEffect(() => {
    if (!resumeRun?.run || activeChat?.id !== resumeRun.id) return;
    setResumeRun(null);
    // Tool results since the user message are already in the snapshot. Only
    // render the prefix here so reconnecting never creates a second tool card.
    const prefix = resumeRun.messages.slice(0, resumeRun.run.base);
    void runStreamTurn({
      resume: resumeRun,
      baseTimeline: buildTimelineFromServerMessages(resumeRun.id, prefix),
    });
  }, [activeChat?.id, resumeRun, runStreamTurn]);

  const handleOnNew = useCallback(
    async (message: AppendMessage) => {
      const text = extractAppendText(message);
      if (!text) return;
      lastPromptFromVoiceRef.current = consumeVoicePrompt();
      if (voice.listening) {
        stopListening();
        setVoice((prev) => ({ ...prev, listening: false, partial: '' }));
      }
      await runStreamTurn({
        prompt: text,
        baseTimeline: timeline,
      });
    },
    [runStreamTurn, timeline, voice.listening],
  );

  const handleOnEdit = useCallback(
    async (message: AppendMessage) => {
      const text = extractAppendText(message);
      if (!text) return;
      lastPromptFromVoiceRef.current = false;
      let targetIdx = 0;
      let serverIndex = 0;
      if (message.parentId === null) {
        targetIdx = 0;
        serverIndex = timeline[0]?.serverIndex ?? 0;
      } else {
        const parentPos = timeline.findIndex((m) => m.id === message.parentId);
        if (parentPos >= 0) {
          targetIdx = parentPos + 1;
          serverIndex = timeline[targetIdx]?.serverIndex ?? activeChat?.messages.length ?? 0;
        }
      }
      await runStreamTurn({
        prompt: text,
        editIndex: serverIndex,
        baseTimeline: timeline.slice(0, targetIdx),
      });
    },
    [activeChat?.messages.length, runStreamTurn, timeline],
  );

  const handleOnReload = useCallback(async () => {
    if (!activeChat?.id) return;
    lastPromptFromVoiceRef.current = false;
    let trimPos = timeline.length;
    while (trimPos > 0 && timeline[trimPos - 1].role === 'assistant') {
      trimPos -= 1;
    }
    await runStreamTurn({
      regenerate: true,
      baseTimeline: timeline.slice(0, trimPos),
    });
  }, [activeChat?.id, runStreamTurn, timeline]);

  const handleOnCancel = useCallback(async () => {
    await stopOngoingStream();
  }, [stopOngoingStream]);

  // Banner errors come from chat loads, creates and settings saves: retrying means reading the
  // current chat (or the lists) again, which is exactly what failed.
  const handleRetryError = useCallback(async () => {
    setBannerError(null);
    if (activeChat?.id) {
      if (persistentRuns) detach();
      await loadChatById(activeChat.id);
      return;
    }
    await Promise.all([refreshChatsList(), refreshStatusAndModels()]);
  }, [activeChat?.id, detach, loadChatById, refreshChatsList, refreshStatusAndModels]);

  const handleToggleVoicePref = useCallback((key: 'sendOnFinal' | 'handsFree') => {
    setVoicePrefs((prev) => {
      const next = { ...prev, [key]: !prev[key] };
      writeVoicePrefs(next);
      if (key === 'handsFree' && !next.handsFree) {
        stopListening();
        setVoice((current) => ({ ...current, listening: false, partial: '' }));
      }
      return next;
    });
  }, []);

  const handleToggleListening = useCallback(() => {
    if (voice.listening) {
      stopListening();
      setVoice((prev) => ({ ...prev, listening: false, partial: '' }));
      return;
    }
    // startListening() stops any speech first: talking over the answer is a barge-in.
    if (startListening()) {
      setVoice((prev) => ({ ...prev, listening: true, partial: '', error: null }));
    }
  }, [voice.listening]);

  const handleStopSpeaking = useCallback(() => {
    stopSpeaking();
    setVoice((prev) => ({ ...prev, speaking: false }));
  }, []);

  const handleDismissVoiceError = useCallback(() => {
    setVoice((prev) => ({ ...prev, error: null }));
  }, []);

  // Keyboard: Enter sends (composer default), Shift+Enter newlines, Esc stops, Ctrl/Cmd+K searches,
  // Ctrl/Cmd+Shift+O starts a chat, Ctrl/Cmd+B toggles the sidebar. Escape never steals a key from
  // an open sheet or from the narrow drawer, which close on it themselves.
  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      const mod = event.metaKey || event.ctrlKey;
      const key = event.key.toLowerCase();
      if (mod && !event.altKey && key === 'k') {
        event.preventDefault();
        setSidebarOpen(true);
        window.setTimeout(() => {
          const input = document.getElementById('chat-search') as HTMLInputElement | null;
          input?.focus();
          input?.select();
        }, 0);
        return;
      }
      if (mod && event.shiftKey && key === 'o') {
        event.preventDefault();
        void handleNewChat();
        return;
      }
      if (mod && !event.shiftKey && !event.altKey && key === 'b') {
        event.preventDefault();
        handleToggleSidebar();
        return;
      }
      if (event.key === 'Escape' && !mod && !event.altKey) {
        if (document.querySelector('.dialog-backdrop')) return;
        if (isNarrow && sidebarOpen) return;
        if (!isStreaming) return;
        event.preventDefault();
        void stopOngoingStream();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [handleNewChat, handleToggleSidebar, isNarrow, isStreaming, sidebarOpen, stopOngoingStream]);

  const runtime = useExternalStoreRuntime<UiMessage>({
    messages: timeline,
    isRunning: isStreaming,
    convertMessage: convertUiMessage,
    onNew: handleOnNew,
    onEdit: handleOnEdit,
    onReload: handleOnReload,
    onCancel: handleOnCancel,
  });

  const thinkingChatKey = activeChat?.id ?? '__draft__';
  const thinkingOpen = Boolean(thinkingOpenByChat[thinkingChatKey]);
  const handleToggleThinking = useCallback(() => {
    setThinkingOpenByChat((prev) => ({
      ...prev,
      [thinkingChatKey]: !prev[thinkingChatKey],
    }));
  }, [thinkingChatKey]);

  const threadCallbacksValue = useMemo(() => {
    const toolsById = new Map<string, ToolCardState>();
    const uiMessagesById = new Map<string, UiMessage>();
    for (const msg of timeline) {
      uiMessagesById.set(msg.id, msg);
      if (msg.parts) {
        for (const p of msg.parts) {
          if (p.kind === 'tool') {
            toolsById.set(p.id, p.tool);
          }
        }
      }
    }
    const statsSeries = timeline
      .filter((msg) => msg.role === 'assistant' && msg.stats)
      .map((msg) => ({
        id: msg.id,
        tokPerSec: msg.stats?.tokens_per_sec ?? msg.stats?.tok_per_sec ?? 0,
      }))
      .filter((entry) => entry.tokPerSec > 0);
    const turnIndex = new Map<string, number>();
    timeline.forEach((msg, index) => turnIndex.set(msg.id, index));
    return {
      toolsById,
      uiMessagesById,
      statsSeries,
      turnIndex,
      thinkingOpen,
      onToggleThinking: handleToggleThinking,
      onToolDecision: handleToolDecision,
      onRetryLast: () => void handleOnReload(),
      speakAnswer,
    };
  }, [handleOnReload, handleToggleThinking, handleToolDecision, thinkingOpen, timeline, speakAnswer]);

  return (
    <AssistantRuntimeProvider runtime={runtime}>
      <ThreadCallbacksContext.Provider value={threadCallbacksValue}>
        <div className={`app-shell${drawerDrag !== null ? ' app-shell--drawer-dragging' : ''}`}>
          <Sidebar
            open={sidebarOpen}
            isNarrow={isNarrow}
            dragOffsetPx={drawerDrag?.offsetPx ?? null}
            dragScrimOpacity={drawerDrag?.scrimOpacity ?? null}
            drawerRef={drawerRef}
            chats={chats}
            activeChatId={activeChat?.id ?? null}
            streamingHint={isStreaming
              ? persistentRuns ? 'The agent will keep working in this chat.' : 'Stops the reply in progress.'
              : undefined}
            query={chatQuery}
            onQueryChange={setChatQuery}
            onClose={() => setSidebarOpen(false)}
            onScrimClick={() => {
              if (!suppressNextClickRef.current) setSidebarOpen(false);
            }}
            onNewChat={() => void handleNewChat()}
            onSelectChat={(id) => void handleSelectChat(id)}
            onRenameChat={handleRenameChat}
            onDeleteChat={handleDeleteChat}
          />

          <main className="main-stage">
            <HeaderBar
              chatTitle={activeChat?.title ?? 'New chat'}
              sidebarOpen={sidebarOpen}
              hasActiveChat={Boolean(activeChat)}
              hasCustomSettings={hasCustomSettings}
              isStreaming={isStreaming}
              modelsData={modelsData}
              engineModel={engineModel}
              engineState={engineState}
              selectedModel={selectedModel}
              onToggleSidebar={handleToggleSidebar}
              onSelectModel={(id) => void handleSelectModel(id)}
              onOpenSettings={() => setSettingsOpen(true)}
              onExportMarkdown={handleExportMarkdown}
              onExportJson={handleExportJson}
              onCopyMarkdown={handleCopyMarkdown}
              onCopyJson={handleCopyJson}
            />

            <AutoRunBanner
              visible={Boolean(activeChat?.auto_run)}
              busy={disablingAutoRun}
              onDisable={() => void handleDisableAutoRun()}
            />

            <ChatThread
              isStreaming={isStreaming}
              engineOnline={engineOnline}
              engineModel={engineModel}
              engineState={engineState}
              selectedModel={selectedModel}
              bannerError={bannerError}
              bootstrapping={engineState === 'loading'}
              hasInstalledModel={hasInstalledModel}
              onDismissError={() => setBannerError(null)}
              onRetryError={() => void handleRetryError()}
              onStop={() => void handleOnCancel()}
              voiceAvailable={voiceAvailable}
              voice={voice}
              voicePrefs={voicePrefs}
              onToggleListening={handleToggleListening}
              onStopSpeaking={handleStopSpeaking}
              onToggleVoicePref={handleToggleVoicePref}
              onDismissVoiceError={handleDismissVoiceError}
            />
          </main>

          <SettingsDialog
            open={settingsOpen}
            theme={theme}
            onThemeChange={handleThemeChange}
            settings={currentSettings}
            contextLength={modelsData?.context_length ?? null}
            saving={savingSettings}
            onClose={() => setSettingsOpen(false)}
            onSave={handleSaveSettings}
          />
        </div>
      </ThreadCallbacksContext.Provider>
    </AssistantRuntimeProvider>
  );
};
