type Status = 'TODO' | 'IN_PROGRESS' | 'DONE';

interface Player {
  id: string;
  name: string;
  online: boolean;
}

interface Task {
  id: number;
  parentId: number | null;
  groupId: number | null;
  title: string;
  description: string;
  status: Status;
  assignees: Player[];
}

interface TaskGroup {
  id: number;
  title: string;
}

interface Snapshot {
  tasks: Task[];
  groups: TaskGroup[];
  players: Player[];
  message: string | null;
}

type TaskOperation =
  | { type: 'unassign'; assigneeId: string }
  | { type: 'status'; status: Status }
  | { type: 'remindTask' };

type Action =
  | { type: 'saveTask'; id: number | null; parentId: number | null; groupId: number | null; title: string; description: string }
  | { type: 'saveGroup'; id: number | null; title: string }
  | { type: 'deleteTask' | 'deleteGroup'; id: number; recursive: boolean; expectedTaskIds: number[] }
  | { type: 'assign'; id: number; targets: string }
  | { type: 'remindPlayer'; targets: string }
  | (TaskOperation & { id: number });

const byId = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;
const input = (id: string) => byId<HTMLInputElement>(id);
const field = <T extends HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement = HTMLInputElement>(
  form: HTMLFormElement, name: string,
) => form.elements.namedItem(name) as T;
const labels = { TODO: '待办', IN_PROGRESS: '进行中', DONE: '已完成' };
const boardMessage = byId('board-message');
const taskDialog = byId<HTMLDialogElement>('task-dialog');
const groupDialog = byId<HTMLDialogElement>('group-dialog');
const taskForm = byId<HTMLFormElement>('task-form');
const groupForm = byId<HTMLFormElement>('group-form');
const assignForm = byId<HTMLFormElement>('assign-form');
let data: Snapshot = { tasks: [], groups: [], players: [], message: null };
const childrenByParent = new Map<number, Task[]>();
const groupsById = new Map<number, TaskGroup>();
let selectedGroup: number | null = null;
let editingTask: number | null = null;
let editingGroup: number | null = null;
let parentForNewTask: number | null = null;
let busy = false;

function element<K extends keyof HTMLElementTagNameMap>(tag: K, text?: string, className?: string) {
  const node = document.createElement(tag);
  if (text !== undefined) node.textContent = text;
  if (className) node.className = className;
  return node;
}

function button(text: string, action: () => void, className?: string) {
  const node = element('button', text, className);
  node.type = 'button';
  node.addEventListener('click', action);
  return node;
}

function notice(container: HTMLElement, message: string, error = false) {
  container.textContent = message;
  container.classList.toggle('error', error);
  container.hidden = !message;
}

async function request(action?: Action, container = boardMessage, onSuccess = () => {}) {
  if (busy) return;
  busy = true;
  const controls = document.querySelectorAll<HTMLButtonElement>('button:not(:disabled)');
  controls.forEach((control) => { control.disabled = true; });
  notice(container, '');
  try {
    const response = await fetch('/tasks/api', action ? {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(action),
    } : undefined);
    const result: Snapshot | { error: string } = await response.json();
    if ('error' in result) throw new Error(result.error);
    if (!response.ok) throw new Error('无法完成操作。');
    updateSnapshot(result);
    if (selectedGroup && !groupById(selectedGroup)) selectedGroup = null;
    onSuccess();
    renderBoard();
    notice(container.closest('dialog')?.open === false ? boardMessage : container, data.message || '');
  } catch (error) {
    notice(container, error instanceof Error ? error.message : '无法连接任务服务。', true);
  } finally {
    busy = false;
    controls.forEach((control) => { control.disabled = false; });
  }
}

function updateSnapshot(snapshot: Snapshot) {
  data = snapshot;
  childrenByParent.clear();
  groupsById.clear();
  for (const task of snapshot.tasks) {
    if (task.parentId === null) continue;
    const children = childrenByParent.get(task.parentId);
    if (children) children.push(task);
    else childrenByParent.set(task.parentId, [task]);
  }
  for (const group of snapshot.groups) groupsById.set(group.id, group);
}

function taskById(id: number | null | undefined) {
  return data.tasks.find((task) => task.id === id);
}

function childrenOf(id: number) {
  return childrenByParent.get(id) ?? [];
}

function groupById(id: number | null) {
  return id === null ? undefined : groupsById.get(id);
}

function assigneeNames(task: Task) {
  return task.assignees.map((player) => player.name).join('、') || '未分配';
}

function matches(task: Task) {
  const filter = byId<HTMLSelectElement>('status-filter').value;
  const text = input('search').value.trim().toLowerCase();
  const matchesStatus = filter === 'ALL' || (filter === 'OPEN' ? task.status !== 'DONE' : task.status === 'DONE');
  return matchesStatus && [task.title, String(task.id), `#${task.id}`, assigneeNames(task)]
    .some((value) => value.toLowerCase().includes(text));
}

function taskRow(task: Task, child = false) {
  const children = child ? [] : childrenOf(task.id);
  const row = element('div', undefined, child ? 'row child' : 'row');
  const details = element('div');
  const group = child ? null : groupById(task.groupId);
  const meta = [group?.title, assigneeNames(task)];
  if (children.length) {
    meta.push(`子任务 ${children.filter((item) => item.status === 'DONE').length}/${children.length}`);
  }
  details.append(
    button(`#${task.id} ${task.title}`, () => openTask(task.id), 'row-title'),
    element('span', meta.filter(Boolean).join('　'), 'row-meta'),
  );
  row.append(details, element('span', labels[task.status], `status ${task.status}`));
  return row;
}

function renderBoard() {
  const groups = byId('groups');
  const activeGroup = groupById(selectedGroup);
  byId('heading').textContent = activeGroup?.title || '全服任务';
  byId('edit-group').hidden = !activeGroup;
  const groupButton = (name: string, id: number | null) => {
    const node = button(name, () => {
      selectedGroup = id;
      renderBoard();
      groups.querySelector<HTMLButtonElement>('[aria-current="true"]')?.focus();
    });
    if (id === selectedGroup) node.setAttribute('aria-current', 'true');
    return node;
  };
  groups.replaceChildren(groupButton('全服任务', null), ...data.groups.map((group) => groupButton(group.title, group.id)));
  byId('players').replaceChildren(...data.players.map((player) => {
    const option = element('option');
    option.value = player.name;
    option.label = player.online ? '在线' : '离线';
    return option;
  }));
  const rows = [];
  for (const task of data.tasks.filter((item) => !item.parentId)) {
    if (selectedGroup && task.groupId !== selectedGroup) continue;
    const children = childrenOf(task.id).filter(matches);
    if (!matches(task) && !children.length) continue;
    rows.push(taskRow(task), ...children.map((child) => taskRow(child, true)));
  }
  byId('task-list').replaceChildren(...(rows.length ? rows : [
    element('p', data.tasks.length ? '当前筛选下没有任务。' : '还没有任务。点击「新建任务」开始。', 'empty'),
  ]));
}

function dialogNotice(dialog: HTMLDialogElement) {
  return dialog.querySelector<HTMLElement>('.notice')!;
}

function openTask(id: number | null = null, parent: number | null = null) {
  editingTask = id;
  parentForNewTask = parent;
  const task = taskById(id);
  const parentTask = taskById(task?.parentId || parent);
  const group = field<HTMLSelectElement>(taskForm, 'groupId');
  byId('task-heading').textContent = task ? `任务 #${id}` : parent ? '新建子任务' : '新建任务';
  byId('task-context').textContent = parentTask ? `主任务 #${parentTask.id} ${parentTask.title}` : '';
  byId('group-field').hidden = Boolean(parentTask);
  taskForm.reset();
  assignForm.reset();
  field(taskForm, 'title').value = task?.title || '';
  field<HTMLTextAreaElement>(taskForm, 'description').value = task?.description || '';
  group.replaceChildren(new Option('未分组', ''), ...data.groups.map((item) => new Option(item.title, String(item.id))));
  group.value = String(parentTask ? '' : (task ? task.groupId : selectedGroup) ?? '');
  notice(dialogNotice(taskDialog), '');
  renderTaskActions();
  if (!taskDialog.open) taskDialog.showModal();
  field(taskForm, 'title').focus();
}

function renderTaskActions() {
  const task = taskById(editingTask);
  byId('existing-task').hidden = !task;
  if (!task) return;
  const children = childrenOf(task.id);
  const state = dialogNotice(taskDialog);
  const update = (action: TaskOperation) => request({ id: task.id, ...action }, state, renderTaskActions);
  const people = task.assignees.map((player) => {
    const node = button(`${player.name} ×`, () => update({ type: 'unassign', assigneeId: player.id }));
    node.setAttribute('aria-label', `移除 ${player.name}`);
    return node;
  });
  byId('assignees').replaceChildren(...(people.length ? people : [element('span', '未分配', 'muted')]));
  const actions = [];
  if (!children.length) {
    if (task.status === 'TODO') actions.push(button('开始任务', () => update({ type: 'status', status: 'IN_PROGRESS' })));
    if (task.status === 'DONE') actions.push(button('重开任务', () => update({ type: 'status', status: 'TODO' })));
    else actions.push(button('完成任务', () => update({ type: 'status', status: 'DONE' })));
  } else {
    actions.push(element('span', `子任务进度 ${children.filter((item) => item.status === 'DONE').length}/${children.length}`, 'muted'));
  }
  if (!task.parentId) actions.push(button('新增子任务', () => openTask(null, task.id)));
  if (task.assignees.length && task.status !== 'DONE') actions.push(button('催办负责人', () => update({ type: 'remindTask' })));
  actions.push(button(children.length ? '连同子任务删除' : '删除任务', () => {
    const expectedTaskIds = [task.id, ...children.map((child) => child.id)];
    request({ type: 'deleteTask', id: task.id, recursive: Boolean(children.length), expectedTaskIds }, state, () => taskDialog.close());
  }, 'danger'));
  byId('task-actions').replaceChildren(...actions);
}

function openGroup(id: number | null = null) {
  editingGroup = id;
  const group = groupById(id);
  byId('group-heading').textContent = group ? '管理任务组' : '新建任务组';
  field(groupForm, 'title').value = group?.title || '';
  const state = dialogNotice(groupDialog);
  const actions = byId('group-actions');
  notice(state, '');
  actions.hidden = !group;
  if (group) {
    const roots = data.tasks.filter((task) => task.groupId === group.id);
    const hasTasks = roots.length > 0;
    actions.replaceChildren(button(hasTasks ? '连同组内任务删除' : '删除任务组', () =>
      request({
        type: 'deleteGroup', id: group.id, recursive: hasTasks,
        expectedTaskIds: roots.flatMap((task) => [task.id, ...childrenOf(task.id).map((child) => child.id)]),
      }, state, () => groupDialog.close()), 'danger'));
  }
  groupDialog.showModal();
}

taskForm.addEventListener('submit', (event) => {
  event.preventDefault();
  const fields = new FormData(taskForm);
  request({
    type: 'saveTask', id: editingTask, parentId: parentForNewTask,
    groupId: fields.get('groupId') ? Number(fields.get('groupId')) : null,
    title: String(fields.get('title') ?? ''), description: String(fields.get('description') ?? ''),
  }, dialogNotice(taskDialog), () => taskDialog.close());
});

assignForm.addEventListener('submit', (event) => {
  event.preventDefault();
  if (editingTask === null) return;
  request({ type: 'assign', id: editingTask, targets: field(assignForm, 'targets').value }, dialogNotice(taskDialog), () => {
    assignForm.reset();
    renderTaskActions();
  });
});

groupForm.addEventListener('submit', (event) => {
  event.preventDefault();
  request({ type: 'saveGroup', id: editingGroup, title: field(groupForm, 'title').value }, dialogNotice(groupDialog), () => groupDialog.close());
});

byId('player-reminder').addEventListener('submit', (event) => {
  event.preventDefault();
  request({ type: 'remindPlayer', targets: input('remind-player').value });
});

for (const close of document.querySelectorAll('[data-close]')) {
  close.addEventListener('click', () => close.closest('dialog')?.close());
}
for (const dialog of [taskDialog, groupDialog]) {
  dialog.addEventListener('cancel', (event) => {
    if (busy) event.preventDefault();
  });
}
byId('refresh').addEventListener('click', () => request());
byId('new-task').addEventListener('click', () => openTask());
byId('new-group').addEventListener('click', () => openGroup());
byId('edit-group').addEventListener('click', () => openGroup(selectedGroup));
byId('status-filter').addEventListener('change', renderBoard);
byId('search').addEventListener('input', renderBoard);
request();
