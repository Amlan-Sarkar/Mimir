const state = {
  view: "home",
  items: [],
  tasks: [],
  collections: [],
  duplicateGroups: [],
  selectedItemId: null,
  selectedDetailTab: "structured",
  highlightQuote: "",
  libraryKind: "all",
  libraryCollectionId: "",
  libraryQuery: "",
  taskFilter: "all",
  recognition: null,
  mediaRecorder: null,
  recordedChunks: [],
  isRecording: false,
  isRecordingAudioFile: false,
  isPaused: false,
  finalTranscript: "",
  askHistory: [],
};

const VIEW_SUBTITLES = {
  home: "Give it information. Get understanding.",
  capture: "Voice, files, screenshots, links, or thoughts — Mimir structures what matters.",
  library: "Organized knowledge with full-text search and preserved original inputs.",
  tasks: "Action items extracted from conversations and documents with source traceability.",
  ask: "Cross-document reasoning, conflict detection, and cited answers.",
};

async function api(url, options = {}) {
  const res = await fetch(url, options);
  if (!res.ok) {
    let msg = `Request failed (${res.status})`;
    try {
      const err = await res.json();
      if (err.detail) msg = err.detail;
    } catch (_) {}
    throw new Error(msg);
  }
  return res.json();
}

function showToast(msg) {
  const el = document.getElementById("toast");
  el.textContent = msg;
  el.classList.remove("hidden");
  setTimeout(() => el.classList.add("hidden"), 3200);
}

function escapeHtml(text) {
  return String(text || "")
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;");
}

function switchView(viewName) {
  state.view = viewName;
  document.querySelectorAll(".nav-item").forEach((b) => {
    b.classList.toggle("active", b.dataset.view === viewName);
  });
  document.querySelectorAll(".view").forEach((v) => {
    v.classList.toggle("active", v.id === `view-${viewName}`);
  });
  const labelMap = { home: "Home", capture: "Capture", library: "Library", tasks: "Tasks", ask: "Ask AI" };
  document.getElementById("view-heading").textContent = labelMap[viewName] || "Mimir";
  document.getElementById("view-subtitle").textContent = VIEW_SUBTITLES[viewName] || "";

  if (viewName === "home") loadDashboard();
  if (viewName === "library") {
    loadCollections();
    loadLibrary();
  }
  if (viewName === "tasks") loadTasks();
  if (viewName === "ask") {
    loadCollections();
    loadAskHistory();
  }
}

async function loadDashboard() {
  try {
    const data = await api("/api/dashboard");
    const s = data.stats;
    document.getElementById("stat-items").textContent = s.total_items;
    document.getElementById("stat-voice").textContent = s.voice_sessions;
    document.getElementById("stat-pending").textContent = s.pending_tasks;
    document.getElementById("stat-decisions").textContent = s.decisions_tracked;
    document.getElementById("nav-task-count").textContent = s.pending_tasks;

    const pendingEl = document.getElementById("home-pending-tasks");
    if (!data.pending_tasks.length) {
      pendingEl.innerHTML = '<div class="empty-state">No pending actions yet. Capture a voice note or file!</div>';
    } else {
      pendingEl.innerHTML = data.pending_tasks
        .map(
          (t) => `
          <div class="task-row" onclick="jumpToItem(${t.item_id || 0})">
            <input type="checkbox" onclick="event.stopPropagation(); toggleTaskDone(${t.id}, true)" />
            <div style="flex:1">
              <div class="card-title">${escapeHtml(t.title)}</div>
              <div class="card-meta">${escapeHtml(t.item_title)} ${t.due_label ? "· Due: " + escapeHtml(t.due_label) : ""}</div>
            </div>
            <span class="tag tag-priority-${escapeHtml(t.priority)}">${escapeHtml(t.priority)}</span>
          </div>`
        )
        .join("");
    }

    const recentEl = document.getElementById("home-recent-items");
    if (!data.recent_items.length) {
      recentEl.innerHTML = '<div class="empty-state">Nothing saved yet. Click Capture or Live Mic to start.</div>';
    } else {
      recentEl.innerHTML = data.recent_items
        .map(
          (it) => `
          <div class="card-row" onclick="jumpToItem(${it.id})">
            <div class="card-row-top">
              <span class="card-title">${escapeHtml(it.title)}</span>
              <span class="tag">${escapeHtml(it.detected_domain)}</span>
            </div>
            <div class="card-snippet">${escapeHtml(it.summary)}</div>
          </div>`
        )
        .join("");
    }
  } catch (err) {
    showToast(err.message);
  }
}

async function loadCollections() {
  try {
    const data = await api("/api/collections");
    state.collections = data.collections || [];
    const filterEl = document.getElementById("library-collection-filter");
    const askScopeEl = document.getElementById("ask-collection-scope");
    const voiceColEl = document.getElementById("voice-collection-select");
    const textColEl = document.getElementById("text-collection-select");

    if (filterEl) {
      filterEl.innerHTML =
        '<option value="">All Collections</option>' +
        state.collections.map((c) => `<option value="${c.id}">${escapeHtml(c.name)} (${c.item_count || 0})</option>`).join("");
      filterEl.value = state.libraryCollectionId;
    }
    if (askScopeEl) {
      const prev = askScopeEl.value;
      askScopeEl.innerHTML =
        '<option value="">Scope: All Knowledge</option>' +
        state.collections.map((c) => `<option value="${c.id}">Scope: ${escapeHtml(c.name)}</option>`).join("");
      askScopeEl.value = prev;
    }
    [voiceColEl, textColEl].forEach((sel) => {
      if (!sel) return;
      const prev = sel.value;
      sel.innerHTML =
        '<option value="">No Collection</option>' +
        state.collections.map((c) => `<option value="${c.id}">${escapeHtml(c.name)}</option>`).join("");
      sel.value = prev;
    });
  } catch (_) {}
}

async function loadLibrary() {
  try {
    const params = new URLSearchParams();
    if (state.libraryQuery.trim()) params.set("q", state.libraryQuery.trim());
    if (state.libraryCollectionId) params.set("collection_id", state.libraryCollectionId);
    if (state.libraryKind === "favorites") {
      params.set("favorites_only", "true");
    } else if (state.libraryKind !== "all") {
      params.set("kind", state.libraryKind);
    }
    const data = await api(`/api/items?${params.toString()}`);
    state.items = data.items;
    renderLibraryList();
    if (state.selectedItemId) {
      const current = state.items.find((x) => x.id === state.selectedItemId);
      if (current) renderItemDetail(current);
    } else if (state.items.length) {
      state.selectedItemId = state.items[0].id;
      renderLibraryList();
      renderItemDetail(state.items[0]);
    } else {
      document.getElementById("library-detail-pane").innerHTML =
        '<div class="empty-state">No matching knowledge items found.</div>';
    }
  } catch (err) {
    showToast(err.message);
  }
}

function renderLibraryList() {
  const listEl = document.getElementById("library-items-list");
  if (!state.items.length) {
    listEl.innerHTML = '<div class="empty-state">Library is empty for this filter.</div>';
    return;
  }
  listEl.innerHTML = state.items
    .map(
      (it) => `
      <div class="card-row ${it.id === state.selectedItemId ? "selected" : ""}" onclick="selectLibraryItem(${it.id})">
        <div class="card-row-top">
          <span class="card-title">${it.is_favorite ? "★ " : ""}${escapeHtml(it.title)}</span>
          <span class="tag">${escapeHtml(it.input_kind)}</span>
        </div>
        <div class="card-meta">${escapeHtml(it.detected_domain)} · ${it.tasks?.length || 0} action(s)${it.match_mode ? ` · ${escapeHtml(it.match_mode)}` : ""}</div>
        <div class="card-snippet">${escapeHtml(it.summary)}</div>
      </div>`
    )
    .join("");
}

window.selectLibraryItem = function (id) {
  state.selectedItemId = id;
  state.highlightQuote = "";
  const item = state.items.find((x) => x.id === id);
  renderLibraryList();
  if (item) renderItemDetail(item);
};

window.jumpToItem = async function (id, quote = "") {
  if (!id) {
    switchView("tasks");
    return;
  }
  state.selectedItemId = id;
  state.highlightQuote = quote || "";
  state.selectedDetailTab = quote ? "extracted" : "structured";
  switchView("library");
  await loadLibrary();
};

function renderItemDetail(item) {
  const pane = document.getElementById("library-detail-pane");
  const st = item.structured || {};
  const ent = st.entities || {};
  const tab = state.selectedDetailTab;

  let tabBody = "";
  if (tab === "structured") {
    const highlights = (st.highlights || []).map((h) => `<li>${escapeHtml(h)}</li>`).join("");
    const decisions = (st.decisions || []).map((d) => `<li>${escapeHtml(d)}</li>`).join("");
    const questions = (st.questions || []).map((q) => `<li>${escapeHtml(q)}</li>`).join("");
    const insights = (st.insights || []).map((i) => `<li>${escapeHtml(i)}</li>`).join("");
    const adaptive = (st.adaptive_items || [])
      .map((a) => `<div class="card-row"><div class="card-title">${escapeHtml(a.label)}</div><div class="card-snippet">${escapeHtml(a.detail)}</div></div>`)
      .join("");

    tabBody = `
      <div>
        <div class="field-label">Summary</div>
        <p>${escapeHtml(item.summary)}</p>
      </div>
      ${highlights ? `<div><div class="field-label">Key Highlights</div><ul>${highlights}</ul></div>` : ""}
      ${decisions ? `<div><div class="field-label">Decisions &amp; Agreements</div><ul>${decisions}</ul></div>` : ""}
      ${questions ? `<div><div class="field-label">Open Questions</div><ul>${questions}</ul></div>` : ""}
      ${insights ? `<div><div class="field-label">Insights</div><ul>${insights}</ul></div>` : ""}
      ${adaptive ? `<div><div class="field-label">Adaptive Output</div><div class="stack-list">${adaptive}</div></div>` : ""}
      <div class="tag-row">
        ${(ent.people || []).map((p) => `<span class="tag">👤 ${escapeHtml(p)}</span>`).join("")}
        ${(ent.dates || []).map((d) => `<span class="tag">📅 ${escapeHtml(d)}</span>`).join("")}
        ${(ent.figures || []).map((f) => `<span class="tag">🔢 ${escapeHtml(f)}</span>`).join("")}
      </div>
      <div>
        <div class="field-label">Your Editable Notes (Original input remains untouched)</div>
        <textarea id="detail-user-notes" class="textarea" rows="3" placeholder="Add personal notes, context, or corrections...">${escapeHtml(item.user_notes)}</textarea>
        <div style="margin-top:8px; display:flex; justify-content:flex-end;">
          <button class="btn btn-secondary btn-sm" onclick="saveItemNotes(${item.id})">Save Notes</button>
        </div>
      </div>
    `;
  } else if (tab === "tasks") {
    const tList = item.tasks || [];
    tabBody = tList.length
      ? `<div class="stack-list">${tList
          .map(
            (t) => `
            <div class="task-row ${t.status === "done" ? "done" : ""}">
              <input type="checkbox" ${t.status === "done" ? "checked" : ""} onchange="toggleTaskDone(${t.id}, this.checked)" />
              <div style="flex:1">
                <div class="card-title task-title">${escapeHtml(t.title)}</div>
                <div class="card-meta">${t.due_label ? "Due: " + escapeHtml(t.due_label) + " · " : ""}Source quote: "${escapeHtml(t.source_quote)}"</div>
              </div>
              <span class="tag tag-priority-${escapeHtml(t.priority)}">${escapeHtml(t.priority)}</span>
            </div>`
          )
          .join("")}</div>`
      : '<div class="empty-state">No action items extracted from this item.</div>';
  } else if (tab === "extracted") {
    let safeText = escapeHtml(item.extracted_text);
    if (state.highlightQuote) {
      const needle = escapeHtml(state.highlightQuote.trim().slice(0, 120));
      if (needle && safeText.includes(needle)) {
        safeText = safeText.replace(needle, `<mark class="quote-highlight" id="trace-quote-anchor">${needle}</mark>`);
      }
    }
    tabBody = `<pre style="white-space:pre-wrap; font-family:inherit; font-size:13px; color:#d4d4d8;">${safeText}</pre>`;
  } else {
    tabBody = `<pre style="white-space:pre-wrap; font-family:inherit; font-size:12px; color:#a1a1aa;">${escapeHtml(item.original_input)}</pre>`;
  }

  const colOptions =
    '<option value="">No Collection</option>' +
    state.collections
      .map(
        (c) =>
          `<option value="${c.id}" ${Number(item.collection_id) === Number(c.id) ? "selected" : ""}>${escapeHtml(c.name)}</option>`
      )
      .join("");

  pane.innerHTML = `
    <div class="panel-header">
      <div>
        <h2>${escapeHtml(item.title)}</h2>
        <div class="card-meta">${escapeHtml(item.detected_domain)} · Source: ${escapeHtml(item.source_ref)} · Engine: ${escapeHtml(item.provider_used)}</div>
      </div>
      <div style="display:flex; gap:6px; flex-wrap:wrap; align-items:center;">
        <select class="select select-sm" onchange="assignItemCollection(${item.id}, this.value)">${colOptions}</select>
        <button class="btn btn-ghost btn-sm" onclick="toggleFavorite(${item.id}, ${!item.is_favorite})">${item.is_favorite ? "★ Starred" : "☆ Star"}</button>
        <a class="btn btn-secondary btn-sm" href="/api/items/${item.id}/export" download>Export .md</a>
        <button class="btn btn-danger btn-sm" onclick="deleteLibraryItem(${item.id})">Delete</button>
      </div>
    </div>
    <div class="detail-tabs">
      <button class="pill ${tab === "structured" ? "active" : ""}" onclick="setDetailTab('structured')">Structured Output</button>
      <button class="pill ${tab === "tasks" ? "active" : ""}" onclick="setDetailTab('tasks')">Actions (${item.tasks?.length || 0})</button>
      <button class="pill ${tab === "extracted" ? "active" : ""}" onclick="setDetailTab('extracted')">Transcript / Extracted</button>
      <button class="pill ${tab === "original" ? "active" : ""}" onclick="setDetailTab('original')">Original Input</button>
    </div>
    <div class="stack-list">${tabBody}</div>
    <div class="related-box" id="related-knowledge-box">
      <div class="field-label">Connected Knowledge</div>
      <div class="muted">Finding related items...</div>
    </div>
  `;

  const anchor = document.getElementById("trace-quote-anchor");
  if (anchor) anchor.scrollIntoView({ behavior: "smooth", block: "center" });

  api(`/api/items/${item.id}/related`)
    .then((res) => {
      const box = document.getElementById("related-knowledge-box");
      if (!box) return;
      const rel = res.related || [];
      if (!rel.length) {
        box.innerHTML = '<div class="field-label">Connected Knowledge</div><div class="muted">No cross-document connections detected yet.</div>';
        return;
      }
      box.innerHTML = `
        <div class="field-label">Connected Knowledge</div>
        <div class="stack-list">
          ${rel
            .map(
              (r) => `
            <div class="card-row" onclick="jumpToItem(${r.id})">
              <div class="card-row-top">
                <span class="card-title">${escapeHtml(r.title)}</span>
                <span class="tag">${escapeHtml(r.input_kind)}</span>
              </div>
              <div class="card-meta">${escapeHtml(r.reason)}</div>
            </div>`
            )
            .join("")}
        </div>
      `;
    })
    .catch(() => {});
}

window.assignItemCollection = async function (id, colVal) {
  await api(`/api/items/${id}`, {
    method: "PATCH",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ collection_id: colVal ? Number(colVal) : null }),
  });
  showToast("Collection updated");
  loadCollections();
  loadLibrary();
};

window.setDetailTab = function (tabName) {
  state.selectedDetailTab = tabName;
  const item = state.items.find((x) => x.id === state.selectedItemId);
  if (item) renderItemDetail(item);
};

window.saveItemNotes = async function (id) {
  const notes = document.getElementById("detail-user-notes").value;
  await api(`/api/items/${id}`, {
    method: "PATCH",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ user_notes: notes }),
  });
  showToast("Notes saved locally");
  loadLibrary();
};

window.toggleFavorite = async function (id, fav) {
  await api(`/api/items/${id}`, {
    method: "PATCH",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ is_favorite: fav }),
  });
  loadLibrary();
};

window.deleteLibraryItem = async function (id) {
  await api(`/api/items/${id}`, { method: "DELETE" });
  state.selectedItemId = null;
  showToast("Item deleted");
  loadLibrary();
  loadDashboard();
};

async function loadTasks() {
  try {
    const data = await api(`/api/tasks?status=${encodeURIComponent(state.taskFilter)}`);
    state.tasks = data.tasks;
    state.duplicateGroups = data.duplicate_groups || [];

    const dupBanner = document.getElementById("duplicate-tasks-banner");
    if (dupBanner) {
      if (state.duplicateGroups.length) {
        dupBanner.classList.remove("hidden");
        dupBanner.innerHTML = `
          <span>Found <strong>${state.duplicateGroups.length}</strong> duplicate pending task group(s).</span>
          <button class="btn btn-primary btn-sm" onclick="mergeDuplicateTaskGroups()">Merge Duplicates</button>
        `;
      } else {
        dupBanner.classList.add("hidden");
        dupBanner.innerHTML = "";
      }
    }

    const listEl = document.getElementById("tasks-board-list");
    if (!state.tasks.length) {
      listEl.innerHTML = '<div class="empty-state">No tasks in this view. Speak a task into Live Mic or add one above!</div>';
      return;
    }
    listEl.innerHTML = state.tasks
      .map(
        (t) => `
        <div class="task-row ${t.status === "done" ? "done" : ""}">
          <input type="checkbox" ${t.status === "done" ? "checked" : ""} onchange="toggleTaskDone(${t.id}, this.checked)" />
          <div style="flex:1">
            <div class="card-title task-title">${escapeHtml(t.title)}</div>
            <div class="card-meta">
              ${t.due_label ? "Due: " + escapeHtml(t.due_label) + " · " : ""}
              Source: ${escapeHtml(t.item_title)}
              ${t.source_quote ? ` · <em>"${escapeHtml(t.source_quote)}"</em>` : ""}
            </div>
          </div>
          <span class="tag tag-priority-${escapeHtml(t.priority)}">${escapeHtml(t.priority)}</span>
          <button class="btn btn-ghost btn-sm" onclick="editTaskPrompt(${t.id})">Edit</button>
          ${t.item_id ? `<button class="btn btn-ghost btn-sm" onclick='jumpToItem(${t.item_id}, ${JSON.stringify(t.source_quote || "")})'>Trace</button>` : ""}
          <button class="btn btn-danger btn-sm" onclick="deleteTask(${t.id})">✕</button>
        </div>`
      )
      .join("");
  } catch (err) {
    showToast(err.message);
  }
}

window.editTaskPrompt = async function (id) {
  const t = state.tasks.find((x) => x.id === id);
  if (!t) return;
  const newTitle = window.prompt("Edit task title:", t.title);
  if (newTitle === null || !newTitle.trim()) return;
  const newDue = window.prompt("Due label (optional, e.g. Friday):", t.due_label || "");
  await api(`/api/tasks/${id}`, {
    method: "PATCH",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      title: newTitle.trim(),
      due_label: newDue !== null ? newDue.trim() : t.due_label,
    }),
  });
  showToast("Task updated");
  loadTasks();
  loadDashboard();
};

window.mergeDuplicateTaskGroups = async function () {
  for (const grp of state.duplicateGroups) {
    if (grp.length < 2) continue;
    await api("/api/tasks/merge", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        keep_task_id: grp[0].id,
        merge_task_ids: grp.slice(1).map((x) => x.id),
      }),
    });
  }
  showToast("Merged duplicate tasks");
  loadTasks();
  loadDashboard();
};

window.toggleTaskDone = async function (id, done) {
  await api(`/api/tasks/${id}`, {
    method: "PATCH",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ status: done ? "done" : "pending" }),
  });
  loadDashboard();
  if (state.view === "tasks") loadTasks();
  if (state.view === "library") loadLibrary();
};

window.deleteTask = async function (id) {
  await api(`/api/tasks/${id}`, { method: "DELETE" });
  showToast("Task removed");
  loadTasks();
  loadDashboard();
};

// Live Microphone Intelligence
let previewTimer = null;
function scheduleLivePreview() {
  clearTimeout(previewTimer);
  previewTimer = setTimeout(async () => {
    const transcript = document.getElementById("voice-transcript").value.trim();
    if (!transcript) {
      document.getElementById("live-preview-content").textContent =
        "Start speaking or typing to preview detected tasks, deadlines, and people in real time.";
      return;
    }
    try {
      const preview = await api("/api/capture/live-preview", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ transcript }),
      });
      const taskHtml = (preview.tasks || [])
        .map((t) => `<span class="tag tag-priority-${escapeHtml(t.priority)}">✓ ${escapeHtml(t.title)}${t.due_label ? " (" + escapeHtml(t.due_label) + ")" : ""}</span>`)
        .join(" ");
      const peopleHtml = (preview.entities?.people || []).map((p) => `<span class="tag">👤 ${escapeHtml(p)}</span>`).join(" ");
      const dateHtml = (preview.entities?.dates || []).map((d) => `<span class="tag">📅 ${escapeHtml(d)}</span>`).join(" ");
      document.getElementById("live-preview-content").innerHTML =
        `<div class="tag-row">${taskHtml || "<span class='muted'>Listening for tasks/deadlines...</span>"} ${peopleHtml} ${dateHtml}</div>`;
    } catch (_) {}
  }, 260);
}

function setupMicControls() {
  const statusEl = document.getElementById("mic-status");
  const toggleBtn = document.getElementById("mic-toggle-btn");
  const audioBtn = document.getElementById("mic-audio-btn");
  const pauseBtn = document.getElementById("mic-pause-btn");
  const transcriptBox = document.getElementById("voice-transcript");

  const SpeechRec = window.SpeechRecognition || window.webkitSpeechRecognition;

  function stopRec() {
    state.isRecording = false;
    state.isPaused = false;
    if (state.recognition) {
      try { state.recognition.stop(); } catch (_) {}
    }
    statusEl.textContent = "Ready";
    statusEl.classList.remove("recording");
    toggleBtn.textContent = "Start Recording";
    pauseBtn.disabled = true;
    pauseBtn.textContent = "Pause";
  }

  async function startAudioRecorderFallback() {
    if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia || typeof MediaRecorder === "undefined") {
      return showToast("Microphone recording unavailable in this browser context.");
    }
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
      state.recordedChunks = [];
      const rec = new MediaRecorder(stream);
      rec.ondataavailable = (ev) => {
        if (ev.data && ev.data.size > 0) state.recordedChunks.push(ev.data);
      };
      rec.onstop = async () => {
        stream.getTracks().forEach((tr) => tr.stop());
        state.isRecordingAudioFile = false;
        audioBtn.textContent = "Record Audio (Whisper)";
        statusEl.textContent = "Transcribing audio...";
        statusEl.classList.remove("recording");
        const blob = new Blob(state.recordedChunks, { type: rec.mimeType || "audio/webm" });
        const fd = new FormData();
        fd.append("files", blob, "live-mic-recording.webm");
        fd.append("output_mode", document.getElementById("voice-output-mode").value);
        fd.append("title", document.getElementById("voice-title-input").value);
        const colVal = document.getElementById("voice-collection-select")?.value;
        if (colVal) fd.append("collection_id", colVal);
        try {
          const res = await api("/api/capture/upload", { method: "POST", body: fd });
          if (res.items?.length) {
            const saved = res.items[0];
            transcriptBox.value = saved.extracted_text;
            scheduleLivePreview();
            statusEl.textContent = "Saved";
            showToast(`Transcribed & saved "${saved.title}"!`);
            jumpToItem(saved.id);
            loadDashboard();
          }
        } catch (err) {
          statusEl.textContent = "Error";
          showToast(err.message);
        }
      };
      state.mediaRecorder = rec;
      state.isRecordingAudioFile = true;
      rec.start();
      statusEl.textContent = "● Recording Audio";
      statusEl.classList.add("recording");
      audioBtn.textContent = "Stop & Transcribe";
    } catch (err) {
      showToast(`Mic error: ${err.message}`);
    }
  }

  function startRec() {
    if (!SpeechRec) {
      showToast("Live speech captions unsupported — switching to offline audio recorder.");
      startAudioRecorderFallback();
      return;
    }
    state.finalTranscript = transcriptBox.value.trim();
    const rec = new SpeechRec();
    rec.continuous = true;
    rec.interimResults = true;
    rec.lang = "en-US";
    rec.onresult = (ev) => {
      let interim = "";
      for (let i = ev.resultIndex; i < ev.results.length; i++) {
        const res = ev.results[i];
        if (res.isFinal) {
          state.finalTranscript = (state.finalTranscript + " " + res[0].transcript).trim();
        } else {
          interim += res[0].transcript;
        }
      }
      transcriptBox.value = (state.finalTranscript + (interim ? " " + interim : "")).trim();
      scheduleLivePreview();
    };
    rec.onerror = (ev) => {
      stopRec();
      if (ev.error === "network" || ev.error === "service-not-allowed") {
        showToast("Speech API offline/blocked — use Record Audio (Whisper) instead.");
      } else {
        showToast(`Mic error: ${ev.error}`);
      }
    };
    rec.onend = () => {
      if (state.isRecording && !state.isPaused) {
        try { rec.start(); } catch (_) { stopRec(); }
      }
    };
    state.recognition = rec;
    state.isRecording = true;
    state.isPaused = false;
    rec.start();
    statusEl.textContent = "● Listening";
    statusEl.classList.add("recording");
    toggleBtn.textContent = "Stop Recording";
    pauseBtn.disabled = false;
  }

  toggleBtn.addEventListener("click", () => {
    if (state.isRecording) stopRec();
    else startRec();
  });

  if (audioBtn) {
    audioBtn.addEventListener("click", () => {
      if (state.isRecordingAudioFile && state.mediaRecorder) {
        state.mediaRecorder.stop();
      } else {
        startAudioRecorderFallback();
      }
    });
  }

  pauseBtn.addEventListener("click", () => {
    if (!state.isRecording) return;
    if (!state.isPaused) {
      state.isPaused = true;
      try { state.recognition.stop(); } catch (_) {}
      statusEl.textContent = "Paused";
      pauseBtn.textContent = "Resume";
    } else {
      state.isPaused = false;
      try { state.recognition.start(); } catch (_) {}
      statusEl.textContent = "● Listening";
      pauseBtn.textContent = "Pause";
    }
  });

  document.getElementById("mic-demo-btn").addEventListener("click", () => {
    transcriptBox.value =
      "I need to finish Droply's new interface by Sunday. First, fix the download queue. Then test Android compatibility. I should also ask Rahul to review the new design.";
    scheduleLivePreview();
  });

  document.getElementById("mic-clear-btn").addEventListener("click", () => {
    state.finalTranscript = "";
    transcriptBox.value = "";
    scheduleLivePreview();
  });

  transcriptBox.addEventListener("input", () => {
    state.finalTranscript = transcriptBox.value;
    scheduleLivePreview();
  });

  document.getElementById("save-voice-btn").addEventListener("click", async () => {
    if (state.isRecording) stopRec();
    const text = transcriptBox.value.trim();
    if (!text) return showToast("Record or enter a voice transcript first.");
    const btn = document.getElementById("save-voice-btn");
    btn.disabled = true;
    try {
      const saved = await api("/api/capture/text", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          title: document.getElementById("voice-title-input").value,
          text,
          input_kind: "voice",
          output_mode: document.getElementById("voice-output-mode").value,
          collection_id: document.getElementById("voice-collection-select")?.value
            ? Number(document.getElementById("voice-collection-select").value)
            : null,
        }),
      });
      transcriptBox.value = "";
      document.getElementById("voice-title-input").value = "";
      state.finalTranscript = "";
      scheduleLivePreview();
      showToast(`Saved "${saved.title}" with ${saved.tasks?.length || 0} task(s)!`);
      jumpToItem(saved.id);
      loadDashboard();
    } catch (err) {
      showToast(err.message);
    } finally {
      btn.disabled = false;
    }
  });
}

function setupUploadAndTextCapture() {
  const dropZone = document.getElementById("drop-zone");
  const fileInput = document.getElementById("file-input");

  async function handleFiles(fileList) {
    if (!fileList || !fileList.length) return;
    const statusBox = document.getElementById("upload-status");
    statusBox.classList.remove("hidden");
    statusBox.textContent = `Processing ${fileList.length} file(s)...`;

    const fd = new FormData();
    for (const f of fileList) fd.append("files", f);
    fd.append("output_mode", document.getElementById("text-output-mode").value);
    fd.append("title", document.getElementById("capture-title-input").value);
    const colVal = document.getElementById("text-collection-select")?.value;
    if (colVal) fd.append("collection_id", colVal);

    try {
      const res = await api("/api/capture/upload", { method: "POST", body: fd });
      statusBox.textContent = `Processed ${res.items.length} file(s)${res.errors?.length ? ` (${res.errors.length} failed)` : ""}.`;
      if (res.items.length) {
        showToast(`Understood "${res.items[0].title}"`);
        jumpToItem(res.items[0].id);
        loadDashboard();
      }
    } catch (err) {
      statusBox.textContent = `Error: ${err.message}`;
    }
  }

  dropZone.addEventListener("click", () => fileInput.click());
  fileInput.addEventListener("change", () => handleFiles(fileInput.files));
  dropZone.addEventListener("dragover", (e) => {
    e.preventDefault();
    dropZone.classList.add("dragover");
  });
  dropZone.addEventListener("dragleave", () => dropZone.classList.remove("dragover"));
  dropZone.addEventListener("drop", (e) => {
    e.preventDefault();
    dropZone.classList.remove("dragover");
    handleFiles(e.dataTransfer.files);
  });

  document.getElementById("save-text-btn").addEventListener("click", async () => {
    const text = document.getElementById("capture-text-input").value.trim();
    const url = document.getElementById("capture-url-input").value.trim();
    if (!text && !url) return showToast("Paste text or a URL to understand.");
    const btn = document.getElementById("save-text-btn");
    btn.disabled = true;
    try {
      const saved = await api("/api/capture/text", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          title: document.getElementById("capture-title-input").value,
          text,
          url,
          input_kind: url ? "link" : "text",
          output_mode: document.getElementById("text-output-mode").value,
          collection_id: document.getElementById("text-collection-select")?.value
            ? Number(document.getElementById("text-collection-select").value)
            : null,
        }),
      });
      document.getElementById("capture-text-input").value = "";
      document.getElementById("capture-url-input").value = "";
      document.getElementById("capture-title-input").value = "";
      showToast(`Saved "${saved.title}"`);
      jumpToItem(saved.id);
      loadDashboard();
    } catch (err) {
      showToast(err.message);
    } finally {
      btn.disabled = false;
    }
  });
}

async function loadAskHistory() {
  try {
    const res = await api("/api/ask/history");
    const hist = res.history || [];
    const thread = document.getElementById("ask-thread");
    if (!hist.length) {
      state.askHistory = [];
      thread.innerHTML =
        '<div class="empty-state">Ask a question across your voice sessions, uploaded documents, links, and tasks.</div>';
      return;
    }
    state.askHistory = hist;
    thread.innerHTML = "";
    hist.forEach((entry) => {
      const userBubble = document.createElement("div");
      userBubble.className = "ask-bubble user";
      userBubble.textContent = entry.question;
      thread.appendChild(userBubble);

      const botBubble = document.createElement("div");
      botBubble.className = "ask-bubble";
      const citeHtml = (entry.citations || [])
        .map((c) => `<button class="chip-btn" onclick="jumpToItem(${c.item_id})">📄 ${escapeHtml(c.title)}${c.match_mode ? ` (${escapeHtml(c.match_mode)})` : ""}</button>`)
        .join(" ");
      botBubble.innerHTML = `
        <div style="white-space:pre-wrap">${escapeHtml(entry.answer)}</div>
        ${citeHtml ? `<div class="tag-row" style="margin-top:10px">${citeHtml}</div>` : ""}
        <div class="card-meta" style="margin-top:6px">Engine: ${escapeHtml(entry.provider_used)}</div>
      `;
      thread.appendChild(botBubble);
    });
    thread.scrollTop = thread.scrollHeight;
  } catch (_) {}
}

async function sendAskQuestion(questionText) {
  const q = questionText.trim();
  if (!q) return;
  const thread = document.getElementById("ask-thread");
  if (!state.askHistory.length) thread.innerHTML = "";

  state.askHistory.push({ role: "user", text: q });
  const userBubble = document.createElement("div");
  userBubble.className = "ask-bubble user";
  userBubble.textContent = q;
  thread.appendChild(userBubble);

  const botBubble = document.createElement("div");
  botBubble.className = "ask-bubble";
  botBubble.textContent = "Synthesizing across your knowledge...";
  thread.appendChild(botBubble);

  try {
    const scopeCol = document.getElementById("ask-collection-scope")?.value;
    const res = await api("/api/ask", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        question: q,
        collection_id: scopeCol ? Number(scopeCol) : null,
      }),
    });
    const citeHtml = (res.citations || [])
      .map((c) => `<button class="chip-btn" onclick="jumpToItem(${c.item_id})">📄 ${escapeHtml(c.title)}${c.match_mode ? ` (${escapeHtml(c.match_mode)})` : ""}</button>`)
      .join(" ");
    botBubble.innerHTML = `
      <div style="white-space:pre-wrap">${escapeHtml(res.answer)}</div>
      ${citeHtml ? `<div class="tag-row" style="margin-top:10px">${citeHtml}</div>` : ""}
      <div class="card-meta" style="margin-top:6px">Engine: ${escapeHtml(res.provider_used)}</div>
    `;
  } catch (err) {
    botBubble.textContent = `Error: ${err.message}`;
  }
  thread.scrollTop = thread.scrollHeight;
}

async function loadCapabilities() {
  try {
    const h = await api("/api/health");
    const c = h.capabilities || {};
    const el = document.getElementById("settings-capabilities");
    if (!el) return;
    const badge = (label, ok) =>
      `<span class="tag" style="border-color:${ok ? "rgba(16,185,129,0.45)" : "rgba(245,158,11,0.4)"};color:${ok ? "#10b981" : "#f59e0b"}">${ok ? "✓" : "•"} ${label}</span>`;
    el.innerHTML = [
      badge("FTS5", h.fts_enabled),
      badge(`Semantic (${c.semantic_index_count || 0})`, true),
      badge("PDF", c.pdf_ready),
      badge(c.tesseract_ready ? "Tesseract OCR" : "RapidOCR", c.ocr_ready),
      badge("FFmpeg", c.ffmpeg_ready),
      badge("Whisper", c.audio_transcription_ready),
    ].join(" ");
  } catch (_) {}
}

async function loadSettings() {
  try {
    const s = await api("/api/settings");
    document.getElementById("setting-provider").value = s.ai_provider || "offline";
    document.getElementById("setting-model").value = s.model_name || "";
    document.getElementById("setting-key").value = s.api_key_masked || "";
    document.getElementById("setting-ollama").value = s.ollama_url || "http://localhost:11434";
    const labels = {
      offline: "Local Offline Brain",
      gemini: "Hybrid: Gemini AI",
      openai: "Hybrid: OpenAI",
      ollama: "Hybrid: Local Ollama",
    };
    document.getElementById("sidebar-provider-pill").textContent = labels[s.ai_provider] || "Local Offline Brain";
  } catch (_) {}
}

document.addEventListener("DOMContentLoaded", () => {
  document.querySelectorAll(".nav-item").forEach((b) =>
    b.addEventListener("click", () => switchView(b.dataset.view))
  );
  document.querySelectorAll("[data-jump]").forEach((b) =>
    b.addEventListener("click", () => switchView(b.dataset.jump))
  );
  document.getElementById("quick-capture-btn").addEventListener("click", () => switchView("capture"));
  document.getElementById("quick-mic-btn").addEventListener("click", () => {
    switchView("capture");
    document.getElementById("voice-transcript").focus();
  });

  document.querySelectorAll("#library-filters .pill").forEach((p) => {
    p.addEventListener("click", () => {
      document.querySelectorAll("#library-filters .pill").forEach((x) => x.classList.remove("active"));
      p.classList.add("active");
      state.libraryKind = p.dataset.kind;
      loadLibrary();
    });
  });

  let searchTimer = null;
  document.getElementById("library-search-input").addEventListener("input", (e) => {
    state.libraryQuery = e.target.value;
    clearTimeout(searchTimer);
    searchTimer = setTimeout(loadLibrary, 160);
  });

  document.querySelectorAll("#task-filters .pill").forEach((p) => {
    p.addEventListener("click", () => {
      document.querySelectorAll("#task-filters .pill").forEach((x) => x.classList.remove("active"));
      p.classList.add("active");
      state.taskFilter = p.dataset.status;
      loadTasks();
    });
  });

  document.getElementById("add-task-btn").addEventListener("click", async () => {
    const title = document.getElementById("new-task-title").value.trim();
    if (!title) return showToast("Enter a task title.");
    await api("/api/tasks", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        title,
        due_label: document.getElementById("new-task-due").value.trim(),
        priority: document.getElementById("new-task-priority").value,
      }),
    });
    document.getElementById("new-task-title").value = "";
    document.getElementById("new-task-due").value = "";
    loadTasks();
    loadDashboard();
  });

  document.querySelectorAll(".prompt-chips .chip-btn").forEach((c) => {
    c.addEventListener("click", () => sendAskQuestion(c.dataset.prompt));
  });
  document.getElementById("ask-send-btn").addEventListener("click", () => {
    const input = document.getElementById("ask-input");
    const q = input.value;
    input.value = "";
    sendAskQuestion(q);
  });
  document.getElementById("ask-input").addEventListener("keydown", (e) => {
    if (e.key === "Enter") {
      const q = e.target.value;
      e.target.value = "";
      sendAskQuestion(q);
    }
  });

  const modal = document.getElementById("settings-modal");
  document.getElementById("open-settings-btn").addEventListener("click", () => {
    modal.classList.remove("hidden");
    loadCapabilities();
  });
  document.getElementById("close-settings-btn").addEventListener("click", () => modal.classList.add("hidden"));

  const libColFilter = document.getElementById("library-collection-filter");
  if (libColFilter) {
    libColFilter.addEventListener("change", (e) => {
      state.libraryCollectionId = e.target.value;
      loadLibrary();
    });
  }
  const newColBtn = document.getElementById("new-collection-btn");
  if (newColBtn) {
    newColBtn.addEventListener("click", async () => {
      const name = window.prompt("New collection name (e.g., Work, Research, Bills):");
      if (!name || !name.trim()) return;
      await api("/api/collections", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ name: name.trim() }),
      });
      showToast(`Collection "${name.trim()}" created`);
      loadCollections();
    });
  }
  const clearAskBtn = document.getElementById("clear-ask-btn");
  if (clearAskBtn) {
    clearAskBtn.addEventListener("click", async () => {
      await api("/api/ask/history", { method: "DELETE" });
      loadAskHistory();
      showToast("Ask AI history cleared");
    });
  }
  const rebuildBtn = document.getElementById("rebuild-index-btn");
  if (rebuildBtn) {
    rebuildBtn.addEventListener("click", async () => {
      const res = await api("/api/index/rebuild", { method: "POST" });
      showToast(`Rebuilt semantic vectors for ${res.indexed} item(s)`);
      loadCapabilities();
    });
  }
  const importVaultBtn = document.getElementById("import-vault-btn");
  const importVaultInput = document.getElementById("import-vault-input");
  if (importVaultBtn && importVaultInput) {
    importVaultBtn.addEventListener("click", () => importVaultInput.click());
    importVaultInput.addEventListener("change", async () => {
      const f = importVaultInput.files?.[0];
      if (!f) return;
      try {
        const parsed = JSON.parse(await f.text());
        const res = await api("/api/backup/import", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ vault: parsed }),
        });
        showToast(`Restored ${res.imported_items} item(s), ${res.imported_tasks} task(s)`);
        loadCollections();
        loadDashboard();
      } catch (err) {
        showToast(`Import failed: ${err.message}`);
      } finally {
        importVaultInput.value = "";
      }
    });
  }

  document.addEventListener("keydown", (e) => {
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "k") {
      e.preventDefault();
      switchView("library");
      document.getElementById("library-search-input")?.focus();
    }
  });

  document.getElementById("save-settings-btn").addEventListener("click", async () => {
    await api("/api/settings", {
      method: "PUT",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        ai_provider: document.getElementById("setting-provider").value,
        model_name: document.getElementById("setting-model").value.trim(),
        api_key: document.getElementById("setting-key").value.trim(),
        ollama_url: document.getElementById("setting-ollama").value.trim(),
      }),
    });
    await loadSettings();
    modal.classList.add("hidden");
    showToast("Settings saved locally");
  });

  setupMicControls();
  setupUploadAndTextCapture();
  loadCollections();
  loadSettings();
  loadDashboard();
});
