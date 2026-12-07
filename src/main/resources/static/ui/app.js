// 경비 정산 에이전트 학습용 화면. 빌드 도구 없이 기존 REST API만 호출한다.
// 인증은 서버와 같은 HTTP Basic이다. 자격 증명은 이 탭의 sessionStorage에만 둔다.
'use strict';

const STATUS = {
	RECEIVED: ['접수됨', 'neutral'],
	NEEDS_INFO: ['정보 필요', 'warn'],
	REJECTED: ['반려', 'danger'],
	PENDING_APPROVAL: ['승인 대기', 'warn'],
	DECIDING: ['승인 처리 중', 'neutral'],
	APPROVED: ['승인됨', 'ok'],
	PAID: ['지급 완료', 'ok'],
	CANCELLED: ['취소됨', 'neutral'],
	FAILED: ['실패', 'danger'],
};
const VERDICT = { AUTO_APPROVE: '자동 승인', NEEDS_APPROVAL: '팀장 승인 필요', REJECT: '반려', NEEDS_INFO: '정보 보완 필요' };
const CATEGORY = {
	MEAL: '식대', TAXI: '택시', LODGING: '숙박', BOOKS: '도서', SUPPLIES: '사무용품', ENTERTAINMENT: '접대', OTHER: '기타',
};
const PROBLEM_TEXT = {
	'/problems/model-failure': '모델 호출에 실패했습니다. 잠시 뒤 다시 시도해 주세요.',
	'/problems/agent-iteration-limit': '에이전트가 반복 한도 안에 끝내지 못했습니다.',
	'/problems/session-busy': '도우미가 이전 메시지를 처리하고 있습니다. 답을 받은 뒤 다시 보내 주세요.',
};

const $ = (id) => document.getElementById(id);
const state = { user: null, auth: null, isManager: false, selectedClaim: null };

// ---------- 공통 ----------

function el(tag, attrs = {}, ...children) {
	const node = document.createElement(tag);
	for (const [key, value] of Object.entries(attrs)) {
		if (value == null || value === false) continue;
		if (key === 'class') node.className = value;
		else if (key.startsWith('on')) node.addEventListener(key.slice(2), value);
		else node.setAttribute(key, value === true ? '' : value);
	}
	for (const child of children.flat()) {
		if (child == null || child === false) continue;
		node.append(child instanceof Node ? child : document.createTextNode(String(child)));
	}
	return node;
}

function statusChip(status) {
	const [label, tone] = STATUS[status] ?? [status, 'neutral'];
	return el('span', { class: `status tone-${tone}` }, label);
}

const won = new Intl.NumberFormat('ko-KR');
function money(amount, currency) {
	if (amount == null) return '금액 미상';
	return currency && currency !== 'KRW' ? `${won.format(amount)} ${currency}` : `${won.format(amount)}원`;
}
function when(value) {
	return value ? value.replace('T', ' ').slice(0, 16) : '일시 미상';
}

function showMessage(node, text, tone = 'error') {
	node.textContent = text;
	node.className = `message ${tone}`;
	node.hidden = !text;
}

function setBusy(button, busy) {
	button.disabled = busy;
	button.classList.toggle('busy', busy);
	button.setAttribute('aria-busy', String(busy));
}

class ApiError extends Error {
	constructor(status, problem) {
		// 검증 실패(400)는 기본 오류 본문에 설명이 없어 화면에서 안내 문구를 정한다.
		const fallback = status === 400 ? '입력값이 올바르지 않습니다. 빈 칸과 글자 수 제한을 확인해 주세요.' : `요청 실패(${status})`;
		super(PROBLEM_TEXT[problem?.type] ?? problem?.detail ?? problem?.title ?? fallback);
		this.status = status;
		this.problem = problem;
	}
}

// X-Requested-With를 보내면 Spring Security가 401에 WWW-Authenticate를 붙이지 않아
// 브라우저 기본 로그인 팝업이 뜨지 않는다.
async function api(path, { method = 'GET', body, auth = state.auth, accept = 'application/json' } = {}) {
	const headers = { Accept: accept, 'X-Requested-With': 'XMLHttpRequest' };
	if (auth) headers.Authorization = auth;
	if (body !== undefined) headers['Content-Type'] = 'application/json';
	const response = await fetch(path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
	if (response.status === 401 && state.auth) {
		logout('인증이 만료됐습니다. 다시 로그인해 주세요.');
	}
	if (!response.ok) {
		let problem = null;
		try { problem = await response.json(); } catch { /* 본문 없는 오류 */ }
		throw new ApiError(response.status, problem);
	}
	return response;
}

// ---------- 로그인 ----------

async function login(username, password) {
	const auth = 'Basic ' + btoa(`${username}:${password}`);
	await api('/api/claims', { auth });
	// 승인함 권한은 화면이 추측하지 않고 서버 응답(200 / 403)으로 정한다.
	let isManager = false;
	try {
		await api('/api/approvals', { auth });
		isManager = true;
	} catch (error) {
		if (error.status !== 403) throw error;
	}
	state.user = username;
	state.auth = auth;
	state.isManager = isManager;
	sessionStorage.setItem('expense.session', JSON.stringify({ user: username, auth, isManager }));
	enterApp();
}

function logout(message) {
	sessionStorage.removeItem('expense.session');
	Object.assign(state, { user: null, auth: null, isManager: false, selectedClaim: null });
	$('app-view').hidden = true;
	$('session').hidden = true;
	$('login-view').hidden = false;
	$('claim-detail').hidden = true;
	$('progress').hidden = true;
	$('chat-log').replaceChildren();
	// 다음 사용자에게 이전 사용자의 목록이 보이거나, 늦게 온 응답이 그려지지 않게 한다.
	claimsGeneration++;
	approvalsGeneration++;
	detailGeneration++;
	$('claims-list').replaceChildren();
	$('approvals-list').replaceChildren();
	$('approval-count').textContent = '';
	showMessage($('approval-notice'), '');
	showMessage($('login-error'), message ?? '');
}

function enterApp() {
	$('login-view').hidden = true;
	$('app-view').hidden = false;
	$('session').hidden = false;
	$('session-user').textContent = state.user;
	$('tab-approvals').hidden = !state.isManager;
	selectTab('claims');
	loadClaims();
	if (state.isManager) loadApprovals();
}

$('login-form').addEventListener('submit', async (event) => {
	event.preventDefault();
	const form = event.currentTarget;
	const button = $('login-submit');
	if (button.disabled) return;
	setBusy(button, true);
	showMessage($('login-error'), '');
	try {
		await login(form.username.value, form.password.value);
	} catch (error) {
		showMessage($('login-error'), error.status === 401 ? '비밀번호가 맞지 않습니다.' : error.message);
	} finally {
		setBusy(button, false);
	}
});
$('logout').addEventListener('click', () => logout());

// ---------- 탭 ----------

const TABS = ['claims', 'approvals', 'assistant'];
function selectTab(name) {
	for (const tab of TABS) {
		const selected = tab === name;
		$(`tab-${tab}`).setAttribute('aria-selected', String(selected));
		$(`tab-${tab}`).tabIndex = selected ? 0 : -1;
		$(`panel-${tab}`).hidden = !selected;
	}
	if (name === 'approvals') loadApprovals();
}
for (const tab of TABS) $(`tab-${tab}`).addEventListener('click', () => selectTab(tab));
document.querySelector('.tabs').addEventListener('keydown', (event) => {
	if (event.key !== 'ArrowRight' && event.key !== 'ArrowLeft') return;
	const visible = TABS.filter((tab) => !$(`tab-${tab}`).hidden);
	const current = visible.findIndex((tab) => $(`tab-${tab}`).getAttribute('aria-selected') === 'true');
	const next = visible[(current + (event.key === 'ArrowRight' ? 1 : visible.length - 1)) % visible.length];
	selectTab(next);
	$(`tab-${next}`).focus();
});

// ---------- 내 신청 목록 ----------

let claimsGeneration = 0;
async function loadClaims() {
	const generation = ++claimsGeneration;
	const box = $('claims-list');
	// 이미 보이는 목록은 새로 받는 동안 그대로 둔다(스크롤·선택 유지). 처음 읽을 때만 자리표시를 띄운다.
	if (!box.querySelector('.claim-list')) box.replaceChildren(el('p', { class: 'empty' }, '불러오는 중…'));
	try {
		const claims = await (await api('/api/claims')).json();
		if (generation !== claimsGeneration) return;
		if (claims.length === 0) {
			box.replaceChildren(el('p', { class: 'empty' }, '아직 신청한 건이 없습니다. 왼쪽에서 영수증을 붙여 넣고 신청해 보세요.'));
			return;
		}
		box.replaceChildren(el('ul', { class: 'claim-list' }, claims.map((claim) => el('li', {},
			el('button', {
				type: 'button', class: 'claim-row', 'data-id': claim.id,
				'aria-current': claim.id === state.selectedClaim ? 'true' : null,
				onclick: () => showClaim(claim.id),
			},
			statusChip(claim.status),
			el('span', { class: 'merchant' }, claim.merchant ?? '가맹점 미상'),
			el('span', { class: 'amount' }, money(claim.amount)),
			el('span', { class: 'when' }, `사용 ${when(claim.spentAt)} · `, el('span', { class: 'id' }, claim.id.slice(0, 8))))))));
	} catch (error) {
		if (generation !== claimsGeneration) return;
		box.replaceChildren(el('p', { class: 'message error' }, `목록을 불러오지 못했습니다: ${error.message} `,
			el('button', { type: 'button', class: 'btn btn-quiet', onclick: loadClaims }, '다시 시도')));
	}
}
$('claims-refresh').addEventListener('click', loadClaims);

let detailGeneration = 0;
async function showClaim(id) {
	const generation = ++detailGeneration;
	state.selectedClaim = id;
	for (const row of document.querySelectorAll('.claim-row')) {
		row.setAttribute('aria-current', String(row.dataset.id === id));
	}
	const panel = $('claim-detail');
	panel.hidden = false;
	panel.replaceChildren(el('p', { class: 'muted' }, '불러오는 중…'));
	try {
		const claim = await (await api(`/api/claims/${id}`)).json();
		if (generation !== detailGeneration) return;
		renderClaim(claim);
		panel.scrollIntoView({ block: 'nearest' });
	} catch (error) {
		if (generation !== detailGeneration) return;
		panel.replaceChildren(el('p', { class: 'message error' }, `신청을 불러오지 못했습니다: ${error.message}`));
	}
}

function renderClaim(claim) {
	const e = claim.extracted;
	const panel = $('claim-detail');
	panel.hidden = false;
	// replaceChildren은 null을 "null" 글자로 바꾸므로 빈 슬롯을 먼저 걸러 낸다.
	panel.replaceChildren(...[
		el('div', { class: 'detail-head' }, el('h2', {}, '신청 결과'), statusChip(claim.status),
			claim.verdict && el('span', { class: 'muted' }, `판정: ${VERDICT[claim.verdict] ?? claim.verdict}`)),
		el('p', { class: 'id' }, `ID ${claim.id}`),
		e ? el('dl', { class: 'facts' },
			el('dt', {}, '가맹점'), el('dd', {}, e.merchant ?? '미상'),
			el('dt', {}, '금액'), el('dd', {}, money(e.amount, e.currency)),
			el('dt', {}, '사용 일시'), el('dd', {}, when(e.spentAt)),
			el('dt', {}, '분류'), el('dd', {}, CATEGORY[e.category] ?? e.category ?? '미상'),
			el('dt', {}, '참석자'), el('dd', {}, e.attendees?.length ? e.attendees.join(', ') : '없음'),
			e.note ? [el('dt', {}, '메모'), el('dd', {}, e.note)] : null)
			: el('p', { class: 'muted' }, '추출된 정보가 없습니다.'),
		claim.reasons?.length ? el('div', { class: 'stack' }, el('h3', {}, '판정 사유(결정적 규칙)'),
			el('ul', { class: 'reasons' }, claim.reasons.map((r) => el('li', {}, r.message)))) : null,
		claim.reviewNotes ? el('div', { class: 'notes' }, el('h3', {}, '정책 검토 에이전트 의견(참고용, 판정에 쓰이지 않음)'),
			el('p', {}, claim.reviewNotes.summary),
			claim.reviewNotes.concerns?.length ? el('ul', {}, claim.reviewNotes.concerns.map((c) => el('li', {}, c))) : null) : null,
		claim.status === 'PENDING_APPROVAL'
			? el('p', { class: 'message' }, '팀장 승인을 기다리는 중입니다. 팀장 계정으로 로그인해 승인함에서 처리할 수 있고, 도우미에게 취소를 부탁할 수도 있습니다.')
			: null,
		retryBlock(claim),
	].filter(Boolean));
}

function spinnerButton(label, className = 'btn btn-primary') {
	return el('button', { type: 'button', class: className }, el('span', { class: 'label' }, label), el('span', { class: 'spinner', 'aria-hidden': 'true' }));
}

const RETRY_CONFLICT_TEXT = '지금은 다시 시도할 수 없습니다. 아직 처리 중이면 5분 뒤에 다시 눌러 주세요.';

// 실패했거나 멈춘 신청을 누가 다시 시도할지 안내한다. 5분 기준 같은 최종 판단은 서버가 하고, 대상이 아니면 409가 온다.
function retryBlock(claim) {
	if (!['FAILED', 'RECEIVED', 'DECIDING'].includes(claim.status)) return null;
	if (claim.decidedBy) {
		// 팀장 결정 뒤 멈춘 건은 결정을 바꾸지 않도록 결정한 팀장만 다시 시도한다.
		return el('p', { class: 'message' }, `팀장(${claim.decidedBy})의 결정이 처리되다 멈췄습니다. 팀장이 승인함의 "멈춘 결정"에서 같은 결정으로 다시 시도할 수 있습니다.`);
	}
	const notice = el('p', { class: 'message error', role: 'alert', hidden: true });
	const button = spinnerButton('다시 시도');
	button.addEventListener('click', async () => {
		if (button.disabled) return;
		setBusy(button, true);
		notice.hidden = true;
		try {
			const result = await (await api(`/api/claims/${claim.id}/retry`, { method: 'POST' })).json();
			renderClaim(result);
		} catch (error) {
			showMessage(notice, error.status === 409 ? RETRY_CONFLICT_TEXT : `다시 시도하지 못했습니다: ${error.message}`);
		} finally {
			setBusy(button, false);
			loadClaims();
		}
	});
	const text = claim.status === 'FAILED'
		? '처리에 실패한 신청입니다. 같은 영수증으로 다시 처리할 수 있습니다.'
		: '아직 처리 중으로 표시된 신청입니다. 5분 넘게 그대로라면 처리가 멈춘 것이니 다시 시도할 수 있습니다.';
	return el('div', { class: 'retry stack' }, el('p', { class: 'message' }, text), el('div', {}, button), notice);
}

// ---------- 새 신청 ----------

function lastWeekday() {
	const day = new Date();
	do day.setDate(day.getDate() - 1); while (day.getDay() === 0 || day.getDay() === 6);
	const pad = (n) => String(n).padStart(2, '0');
	return `${day.getFullYear()}-${pad(day.getMonth() + 1)}-${pad(day.getDate())}`;
}
// 금액을 조금씩 바꿔 같은 샘플을 다시 눌러도 중복 의심으로 묶이지 않게 한다.
const jitter = (base, step) => won.format(base + step * Math.floor(Math.random() * 9));
const SAMPLES = {
	taxi: () => ({ receiptText: `카카오T 택시 ${lastWeekday()} 08:15 판교역→본사 결제 ${jitter(18200, 100)}원`, memo: '' }),
	dinner: () => ({ receiptText: `한식당 소담 역삼점 ${lastWeekday()} 19:00 저녁 합계 ${jitter(184000, 1000)}원`, memo: '팀 회식, 참석: 김철수, 이영희, 박민수' }),
	lunch: () => ({ receiptText: `김밥천국 강남점 ${lastWeekday()} 12:10 점심 합계 ${jitter(9000, 100)}원`, memo: '' }),
	card: () => ({ receiptText: `교보문고 광화문점 ${lastWeekday()} 14:00 도서 결제 ${jitter(28000, 100)}원 카드 4111-1111-1111-1111`, memo: '' }),
};
for (const button of document.querySelectorAll('[data-sample]')) {
	button.addEventListener('click', () => {
		const sample = SAMPLES[button.dataset.sample]();
		const form = $('claim-form');
		form.receiptText.value = sample.receiptText;
		form.memo.value = sample.memo;
		form.receiptText.focus();
	});
}

$('claim-form').addEventListener('submit', async (event) => {
	event.preventDefault();
	const form = event.currentTarget;
	const button = $('claim-submit');
	if (button.disabled) return;
	const input = { receiptText: form.receiptText.value.trim(), memo: form.memo.value.trim() || null };
	if (!input.receiptText) return;
	setBusy(button, true);
	showMessage($('claim-error'), '');
	$('claim-detail').hidden = true;
	try {
		const claim = form.stream.checked ? await submitStreaming(input) : await (await api('/api/claims', { method: 'POST', body: input })).json();
		// 성공한 입력만 비운다. 실패하면 입력을 그대로 두고 다시 시도할 수 있게 한다.
		form.receiptText.value = '';
		form.memo.value = '';
		state.selectedClaim = claim.id;
		renderClaim(claim);
	} catch (error) {
		showMessage($('claim-error'), `신청에 실패했습니다: ${error.message}`);
	} finally {
		setBusy(button, false);
		loadClaims();
	}
});

// EventSource는 POST와 인증 헤더를 못 쓰므로 fetch 스트림을 직접 읽는다.
async function submitStreaming(input) {
	const events = $('progress-events');
	const text = $('progress-text');
	events.replaceChildren();
	text.textContent = '';
	$('progress').hidden = false;
	const response = await api('/api/claims/stream', { method: 'POST', body: input, accept: 'text/event-stream' });
	const reader = response.body.pipeThrough(new TextDecoderStream()).getReader();
	let buffer = '';
	for (;;) {
		const { value, done } = await reader.read();
		if (done) break;
		buffer += value;
		const blocks = buffer.split(/\r?\n\r?\n/);
		buffer = blocks.pop();
		for (const block of blocks) {
			const result = handleSseBlock(block, events, text);
			if (result) return result;
		}
	}
	throw new ApiError(0, { detail: '결과를 받기 전에 연결이 끊겼습니다. 목록에서 상태를 확인해 주세요.' });
}

function handleSseBlock(block, events, text) {
	let name = 'message';
	let data = '';
	for (const line of block.split(/\r?\n/)) {
		if (line.startsWith('event:')) name = line.slice(6).trim();
		else if (line.startsWith('data:')) data += line.slice(5).replace(/^ /, '');
	}
	if (!data) return null;
	const payload = JSON.parse(data);
	switch (name) {
		case 'node':
			if (payload.phase === 'completed') {
				events.append(el('li', {}, `${payload.path}${payload.node} 완료`));
				events.scrollTop = events.scrollHeight;
			}
			return null;
		case 'tool':
			events.append(el('li', { class: 'tool' }, `도구 호출: ${payload.name}`));
			return null;
		case 'text':
			text.textContent += payload.text;
			return null;
		case 'result':
		case 'interrupted':
			events.append(el('li', {}, name === 'interrupted' ? '팀장 승인 대기로 멈춤' : '완료'));
			return payload;
		case 'error':
			throw new ApiError(0, payload);
		default:
			return null;
	}
}

// ---------- 승인함 ----------

let approvalsGeneration = 0;
async function loadApprovals() {
	if (!state.isManager) return;
	loadStuck();
	const generation = ++approvalsGeneration;
	const box = $('approvals-list');
	if (!box.childElementCount) box.replaceChildren(el('p', { class: 'empty' }, '불러오는 중…'));
	try {
		const items = await (await api('/api/approvals')).json();
		if (generation !== approvalsGeneration) return;
		$('approval-count').textContent = items.length ? String(items.length) : '';
		box.replaceChildren(...(items.length ? items.map(renderApproval)
			: [el('p', { class: 'empty' }, '승인을 기다리는 건이 없습니다. 팀원이 한도를 넘는 건을 신청하면 여기에 나타납니다.')]));
	} catch (error) {
		if (generation !== approvalsGeneration) return;
		box.replaceChildren(el('p', { class: 'message error' }, `승인 목록을 불러오지 못했습니다: ${error.message} `,
			el('button', { type: 'button', class: 'btn btn-quiet', onclick: loadApprovals }, '다시 시도')));
	}
}
$('approvals-refresh').addEventListener('click', loadApprovals);

let stuckGeneration = 0;
async function loadStuck() {
	const generation = ++stuckGeneration;
	const box = $('stuck-list');
	try {
		const items = await (await api('/api/approvals/stuck')).json();
		if (generation !== stuckGeneration) return;
		box.replaceChildren(...(items.length ? items.map(renderStuck)
			: [el('p', { class: 'empty' }, '멈춘 결정이 없습니다.')]));
	} catch (error) {
		if (generation !== stuckGeneration) return;
		box.replaceChildren(el('p', { class: 'message error' }, `멈춘 결정을 불러오지 못했습니다: ${error.message}`));
	}
}

function renderStuck(item) {
	const e = item.extracted ?? {};
	const decision = item.approved ? '승인' : '반려';
	const notice = el('p', { class: 'message error', role: 'alert', hidden: true });
	const button = spinnerButton(`같은 결정(${decision})으로 다시 시도`);
	button.addEventListener('click', async () => {
		if (button.disabled) return;
		setBusy(button, true);
		notice.hidden = true;
		try {
			const claim = await (await api(`/api/approvals/${item.id}/retry`, { method: 'POST' })).json();
			showMessage($('approval-notice'), `${item.claimantId}의 ${e.merchant ?? ''} 건을 같은 결정(${decision})으로 다시 처리했습니다. 결과: ${STATUS[claim.status]?.[0] ?? claim.status}`, 'ok');
			loadApprovals();
		} catch (error) {
			showMessage(notice, error.status === 409 ? RETRY_CONFLICT_TEXT : `다시 시도하지 못했습니다: ${error.message}`);
			if (error.status !== 409) loadStuck();
		} finally {
			setBusy(button, false);
		}
	});
	return el('article', { class: 'panel approval' },
		el('div', { class: 'detail-head' }, el('h3', {}, `${item.claimantId} · ${e.merchant ?? '가맹점 미상'}`), statusChip(item.status),
			el('span', { class: 'num' }, money(e.amount, e.currency)), el('span', { class: 'id' }, item.id.slice(0, 8))),
		el('p', {}, `내 결정: ${decision}`, item.comment ? `, 코멘트 "${item.comment}"` : ''),
		item.status === 'DECIDING' ? el('p', { class: 'muted' }, '아직 처리 중일 수 있습니다. 5분 넘게 그대로일 때만 다시 시도할 수 있습니다.') : null,
		el('div', { class: 'approval-actions' }, button),
		notice);
}

function renderApproval(item) {
	const e = item.extracted ?? {};
	const comment = el('input', { type: 'text', maxlength: '500', placeholder: '선택 입력' });
	const notice = el('p', { class: 'message error', role: 'alert', hidden: true });
	const approve = el('button', { type: 'button', class: 'btn btn-primary' }, el('span', { class: 'label' }, '승인'), el('span', { class: 'spinner', 'aria-hidden': 'true' }));
	const reject = el('button', { type: 'button', class: 'btn btn-danger' }, el('span', { class: 'label' }, '반려'), el('span', { class: 'spinner', 'aria-hidden': 'true' }));
	const card = el('article', { class: 'panel approval' },
		el('div', { class: 'detail-head' }, el('h3', {}, `${item.claimantId} · ${e.merchant ?? '가맹점 미상'}`),
			el('span', { class: 'num' }, money(e.amount, e.currency)), el('span', { class: 'id' }, item.id.slice(0, 8))),
		item.question ? el('pre', { class: 'question' }, item.question)
			: el('p', { class: 'muted' }, `사용 ${when(e.spentAt)} · ${item.reasons.map((r) => r.message).join(', ')}`),
		el('div', { class: 'approval-actions' }, el('label', { class: 'field' }, '코멘트', comment), approve, reject),
		notice);
	const decide = async (approved, button) => {
		if (approve.disabled) return;
		approve.disabled = reject.disabled = true;
		setBusy(button, true);
		notice.hidden = true;
		try {
			const claim = await (await api(`/api/approvals/${item.id}`, {
				method: 'POST', body: { approved, comment: comment.value.trim() || null },
			})).json();
			showMessage($('approval-notice'), `${item.claimantId}의 ${e.merchant ?? ''} 건을 ${approved ? '승인' : '반려'}했습니다. 결과: ${STATUS[claim.status]?.[0] ?? claim.status}`, 'ok');
			loadApprovals();
		} catch (error) {
			const text = error.status === 409 ? '이미 처리됐거나 취소된 건입니다. 목록을 새로 고칩니다.' : `처리에 실패했습니다: ${error.message}`;
			showMessage(notice, text);
			if (error.status === 409 || error.status === 502) loadApprovals();
		} finally {
			setBusy(button, false);
			approve.disabled = reject.disabled = false;
		}
	};
	approve.addEventListener('click', () => decide(true, approve));
	reject.addEventListener('click', () => decide(false, reject));
	return card;
}

// ---------- 도우미 ----------

$('chat-message').addEventListener('keydown', (event) => {
	if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
		event.preventDefault();
		$('chat-form').requestSubmit();
	}
});

$('chat-form').addEventListener('submit', async (event) => {
	event.preventDefault();
	const input = $('chat-message');
	const button = $('chat-submit');
	const message = input.value.trim();
	if (!message || button.disabled) return;
	const log = $('chat-log');
	log.append(el('li', { class: 'bubble me' }, message));
	const pending = el('li', { class: 'bubble bot pending' }, '답을 생각하는 중…');
	log.append(pending);
	log.scrollTop = log.scrollHeight;
	input.value = '';
	setBusy(button, true);
	showMessage($('chat-error'), '');
	try {
		const reply = await (await api('/api/assistant/messages', { method: 'POST', body: { message } })).json();
		pending.textContent = reply.reply;
		pending.classList.remove('pending');
		loadClaims();
		loadApprovals();
	} catch (error) {
		pending.remove();
		input.value = message;
		showMessage($('chat-error'), error.message);
	} finally {
		setBusy(button, false);
		log.scrollTop = log.scrollHeight;
		input.focus();
	}
});

// ---------- 시작 ----------

const saved = JSON.parse(sessionStorage.getItem('expense.session') ?? 'null');
if (saved) {
	Object.assign(state, { user: saved.user, auth: saved.auth, isManager: saved.isManager });
	enterApp();
}
