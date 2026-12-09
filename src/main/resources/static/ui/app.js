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
const state = { user: null, auth: null, isManager: false, isIssuer: false, selectedClaim: null, cards: new Map(), lastApproval: null };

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
	// 역할도 화면이 추측하지 않고 서버 응답으로 정한다. 직원 확인이 200이면 직원, 401이면 비밀번호 오류(호출한 쪽에서 안내),
	// 403이면 인증은 됐지만 직원이 아닌 계정(카드사)이다.
	let isIssuer = false;
	try {
		await api('/api/claims', { auth });
	} catch (error) {
		if (error.status !== 403) throw error;
		isIssuer = true;
	}
	let isManager = false;
	if (!isIssuer) {
		try {
			await api('/api/approvals', { auth });
			isManager = true;
		} catch (error) {
			if (error.status !== 403) throw error;
		}
	}
	state.user = username;
	state.auth = auth;
	state.isManager = isManager;
	state.isIssuer = isIssuer;
	sessionStorage.setItem('expense.session', JSON.stringify({ user: username, auth, isManager, isIssuer }));
	enterApp();
}

function logout(message) {
	sessionStorage.removeItem('expense.session');
	Object.assign(state, { user: null, auth: null, isManager: false, isIssuer: false, selectedClaim: null, cards: new Map(), lastApproval: null });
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
	cardsGeneration++;
	$('claims-list').replaceChildren();
	$('card-list').replaceChildren();
	$('claim-form').reset();
	showMessage($('claim-error'), '');
	updateSamples();
	$('issuer-sent').replaceChildren();
	showMessage($('issuer-result'), '');
	$('issuer-resend').disabled = true;
	renderIssuerSent();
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
	// 카드사 계정은 직원 화면(내 신청, 도우미)을 쓸 수 없고, 직원은 카드사 화면을 보지 않는다.
	$('tab-claims').hidden = state.isIssuer;
	$('tab-assistant').hidden = state.isIssuer;
	$('tab-issuer').hidden = !state.isIssuer;
	$('tab-approvals').hidden = !state.isManager;
	if (state.isIssuer) {
		selectTab('issuer');
		fillPreset('taxi');
		renderIssuerSent();
		return;
	}
	selectTab('claims');
	loadClaims();
	loadCards();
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

const TABS = ['claims', 'approvals', 'issuer', 'assistant'];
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

// 결제 기준은 카드 승인 내역이다. 옛 신청(card == null)은 영수증에서 읽은 값으로 대신 보여 준다.
function paymentBasis(item) {
	const { card, extracted: e } = item;
	if (card) return { merchant: card.merchant, amount: card.amount, currency: card.currency, at: card.approvedAt, approvalNo: card.approvalNo, fromCard: true };
	return { merchant: e?.merchant, amount: e?.amount, currency: e?.currency, at: e?.spentAt, approvalNo: null, fromCard: false };
}

const mismatchTag = (text) => el('span', { class: 'tag tag-warn' }, text);

function cardFacts(card) {
	return el('section', { class: 'fact-block stack tight', 'aria-labelledby': 'facts-card' },
		el('h3', { id: 'facts-card' }, '카드 승인 내역 ', el('span', { class: 'muted small' }, '결제 기준')),
		el('dl', { class: 'facts' },
			el('dt', {}, '승인번호'), el('dd', {}, card.approvalNo),
			el('dt', {}, '금액'), el('dd', {}, money(card.amount, card.currency)),
			el('dt', {}, '가맹점'), el('dd', {}, card.merchant),
			el('dt', {}, '승인 시각'), el('dd', {}, when(card.approvedAt))));
}

function receiptFacts(e, card) {
	const amountDiffers = card && e && e.amount != null && (Number(e.amount) !== Number(card.amount) || (e.currency && e.currency !== card.currency));
	const dateDiffers = card && e && e.spentAt && e.spentAt.slice(0, 10) !== card.approvedAt.slice(0, 10);
	return el('section', { class: 'fact-block stack tight', 'aria-labelledby': 'facts-receipt' },
		el('h3', { id: 'facts-receipt' }, '영수증 판독 ', el('span', { class: 'muted small' }, card ? '모델이 읽은 값, 지급 금액이 아님' : '모델이 읽은 값')),
		e ? el('dl', { class: 'facts' },
			el('dt', {}, '가맹점'), el('dd', {}, e.merchant ?? '미상'),
			el('dt', {}, '금액'), el('dd', {}, money(e.amount, e.currency), amountDiffers ? [' ', mismatchTag('카드와 다름')] : null),
			el('dt', {}, '사용 일시'), el('dd', {}, when(e.spentAt), dateDiffers ? [' ', mismatchTag('카드와 날짜 다름')] : null),
			el('dt', {}, '분류'), el('dd', {}, CATEGORY[e.category] ?? e.category ?? '미상'),
			el('dt', {}, '참석자'), el('dd', {}, e.attendees?.length ? e.attendees.join(', ') : '없음'),
			e.note ? [el('dt', {}, '메모'), el('dd', {}, e.note)] : null)
			: el('p', { class: 'muted' }, '추출된 정보가 없습니다.'));
}

function reasonItem(reason) {
	const mismatch = reason.code === 'RECEIPT_MISMATCH';
	return el('li', { class: mismatch ? 'reason-mismatch' : null }, mismatch ? [mismatchTag('영수증 대사 불일치'), ' '] : null, reason.message);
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
		claim.card ? cardFacts(claim.card)
			: el('p', { class: 'message' }, '카드 승인 내역과 연결되지 않은 이전 방식의 신청입니다. 아래는 영수증에서 읽은 값입니다.'),
		receiptFacts(e, claim.card),
		claim.reasons?.length ? el('div', { class: 'stack' }, el('h3', {}, '판정 사유(결정적 규칙)'),
			el('ul', { class: 'reasons' }, claim.reasons.map(reasonItem))) : null,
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

let cardsGeneration = 0;
async function loadCards() {
	const generation = ++cardsGeneration;
	const box = $('card-list');
	if (!box.childElementCount) box.replaceChildren(el('p', { class: 'empty' }, '불러오는 중…'));
	try {
		const cards = await (await api('/api/card-transactions')).json();
		if (generation !== cardsGeneration) return;
		// 고른 건이 아직 신청 가능하면 선택을 유지하고, 신청돼 사라졌으면 선택도 비운다.
		const selected = selectedCard()?.id;
		state.cards = new Map(cards.map((card) => [card.id, card]));
		if (cards.length === 0) {
			box.replaceChildren(el('p', { class: 'empty' }, '신청할 수 있는 카드 승인 내역이 없습니다. cardco 계정으로 로그인해 카드사 탭에서 승인 내역을 보내면 여기에 나타납니다.'));
		} else {
			box.replaceChildren(...cards.map((card) => el('label', { class: 'card-option' },
				el('input', { type: 'radio', name: 'cardTransactionId', value: card.id, required: true, checked: card.id === selected }),
				el('span', { class: 'card-info' },
					el('strong', {}, card.merchant),
					el('span', { class: 'num card-amount' }, money(card.amount, card.currency)),
					el('span', { class: 'muted small card-meta' }, `${when(card.approvedAt)} 승인 · 승인번호 ${card.approvalNo}`)))));
		}
		updateSamples();
	} catch (error) {
		if (generation !== cardsGeneration) return;
		state.cards = new Map();
		box.replaceChildren(el('p', { class: 'message error' }, `카드 승인 내역을 불러오지 못했습니다: ${error.message} `,
			el('button', { type: 'button', class: 'btn btn-quiet', onclick: loadCards }, '다시 시도')));
		updateSamples();
	}
}
$('cards-refresh').addEventListener('click', loadCards);

function selectedCard() {
	const checked = $('card-list').querySelector('input[name="cardTransactionId"]:checked');
	return checked ? state.cards.get(checked.value) ?? null : null;
}

function updateSamples() {
	const none = !selectedCard();
	for (const button of document.querySelectorAll('[data-sample]')) button.disabled = none;
	$('samples-hint').hidden = !none;
}
$('card-list').addEventListener('change', updateSamples);

const pad2 = (n) => String(n).padStart(2, '0');
function lastWeekday() {
	const day = new Date();
	do day.setDate(day.getDate() - 1); while (day.getDay() === 0 || day.getDay() === 6);
	return `${day.getFullYear()}-${pad2(day.getMonth() + 1)}-${pad2(day.getDate())}`;
}

// 샘플 영수증은 고른 카드 승인 내역에서 만든다. 영수증이 카드와 일치하는지는 서버가 대사한다.
const receiptLine = (card, label, amountText = money(card.amount, card.currency)) =>
	`${card.merchant} ${card.approvedAt.slice(0, 10)} ${card.approvedAt.slice(11, 16)} ${label} ${amountText}`;
const SAMPLES = {
	match: (card) => ({ receiptText: receiptLine(card, '결제'), memo: '' }),
	dinner: (card) => ({ receiptText: receiptLine(card, '저녁 합계'), memo: '팀 회식, 참석: 김철수, 이영희, 박민수' }),
	lunch: (card) => ({ receiptText: receiptLine(card, '식사 합계'), memo: '' }),
	card: (card) => ({ receiptText: `${receiptLine(card, '결제')} 카드 4111-1111-1111-1111`, memo: '' }),
	// 카드 금액에 10,000원을 더해 영수증과 카드가 어긋나는 상황을 만든다.
	mismatch: (card) => ({ receiptText: receiptLine(card, '결제', money(Number(card.amount) + 10000, card.currency)), memo: '' }),
};
for (const button of document.querySelectorAll('[data-sample]')) {
	button.addEventListener('click', () => {
		const card = selectedCard();
		if (!card) return;
		const sample = SAMPLES[button.dataset.sample](card);
		const form = $('claim-form');
		form.receiptText.value = sample.receiptText;
		form.memo.value = sample.memo;
		form.receiptText.focus();
	});
}

// 요청이 처리되기 전에 거절된 신청은 HTTP 상태만 오고 본문이 없을 수 있어 상태로 문구를 정한다.
function claimErrorText(error) {
	if (error.status === 404) return '선택한 카드 승인 내역을 찾을 수 없습니다. 내 카드 내역이 아니거나 사라졌습니다. 목록을 새로 고쳤습니다.';
	if (error.status === 409) return '이미 신청한 카드 승인 내역입니다.';
	return error.message;
}

$('claim-form').addEventListener('submit', async (event) => {
	event.preventDefault();
	const form = event.currentTarget;
	const button = $('claim-submit');
	if (button.disabled) return;
	const card = selectedCard();
	const input = { cardTransactionId: card?.id, receiptText: form.receiptText.value.trim(), memo: form.memo.value.trim() || null };
	if (!input.receiptText) return;
	if (!card) {
		showMessage($('claim-error'), '신청할 카드 승인 내역을 먼저 골라 주세요.');
		return;
	}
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
		// HTTP 상태로 거절됐으면 스트림이 시작되지 않았으니 빈 처리 과정 패널은 닫는다.
		if (error.status) $('progress').hidden = true;
		showMessage($('claim-error'), `신청에 실패했습니다: ${claimErrorText(error)}`);
	} finally {
		setBusy(button, false);
		loadClaims();
		// 신청된 카드 승인 내역은 목록에서 빠지고, 404나 409 뒤에도 서버 기준으로 다시 맞춘다.
		loadCards();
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
	let result = null;
	for (;;) {
		const { value, done } = await reader.read();
		if (done) break;
		buffer += value;
		const blocks = buffer.split(/\r?\n\r?\n/);
		buffer = blocks.pop();
		for (const block of blocks) result ??= handleSseBlock(block, events, text);
	}
	// 결과 이벤트 뒤에도 서버가 스트림을 닫을 때까지 읽는다. 그래야 호출한 쪽이 목록을 다시 읽을 때 신청이 저장돼 있다.
	if (result) return result;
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

// 승인함 카드에서 카드 승인 내역(결제 기준)과 영수증 판독을 한 줄씩 보여 준다.
function basisLines(item, e) {
	const basis = paymentBasis(item);
	return [
		basis.fromCard ? el('p', { class: 'muted' }, `카드 승인 ${when(basis.at)} · 승인번호 ${basis.approvalNo}`) : el('p', { class: 'muted' }, `영수증 기준(카드 승인 내역 없음) · 사용 ${when(basis.at)}`),
		basis.fromCard && item.extracted ? el('p', { class: 'muted' }, `영수증 판독: ${e.merchant ?? '가맹점 미상'} · ${money(e.amount, e.currency)} · ${when(e.spentAt)}`) : null,
	];
}

function renderStuck(item) {
	const e = item.extracted ?? {};
	const basis = paymentBasis(item);
	const decision = item.approved ? '승인' : '반려';
	const notice = el('p', { class: 'message error', role: 'alert', hidden: true });
	const button = spinnerButton(`같은 결정(${decision})으로 다시 시도`);
	button.addEventListener('click', async () => {
		if (button.disabled) return;
		setBusy(button, true);
		notice.hidden = true;
		try {
			const claim = await (await api(`/api/approvals/${item.id}/retry`, { method: 'POST' })).json();
			showMessage($('approval-notice'), `${item.claimantId}의 ${basis.merchant ?? ''} 건을 같은 결정(${decision})으로 다시 처리했습니다. 결과: ${STATUS[claim.status]?.[0] ?? claim.status}`, 'ok');
			loadApprovals();
		} catch (error) {
			showMessage(notice, error.status === 409 ? RETRY_CONFLICT_TEXT : `다시 시도하지 못했습니다: ${error.message}`);
			if (error.status !== 409) loadStuck();
		} finally {
			setBusy(button, false);
		}
	});
	return el('article', { class: 'panel approval' },
		el('div', { class: 'detail-head' }, el('h3', {}, `${item.claimantId} · ${basis.merchant ?? '가맹점 미상'}`), statusChip(item.status),
			el('span', { class: 'num' }, money(basis.amount, basis.currency)), el('span', { class: 'id' }, item.id.slice(0, 8))),
		basisLines(item, e),
		el('p', {}, `내 결정: ${decision}`, item.comment ? `, 코멘트 "${item.comment}"` : ''),
		item.status === 'DECIDING' ? el('p', { class: 'muted' }, '아직 처리 중일 수 있습니다. 5분 넘게 그대로일 때만 다시 시도할 수 있습니다.') : null,
		el('div', { class: 'approval-actions' }, button),
		notice);
}

function renderApproval(item) {
	const e = item.extracted ?? {};
	const basis = paymentBasis(item);
	const comment = el('input', { type: 'text', maxlength: '500', placeholder: '선택 입력' });
	const notice = el('p', { class: 'message error', role: 'alert', hidden: true });
	const approve = el('button', { type: 'button', class: 'btn btn-primary' }, el('span', { class: 'label' }, '승인'), el('span', { class: 'spinner', 'aria-hidden': 'true' }));
	const reject = el('button', { type: 'button', class: 'btn btn-danger' }, el('span', { class: 'label' }, '반려'), el('span', { class: 'spinner', 'aria-hidden': 'true' }));
	const card = el('article', { class: 'panel approval' },
		el('div', { class: 'detail-head' }, el('h3', {}, `${item.claimantId} · ${basis.merchant ?? '가맹점 미상'}`),
			el('span', { class: 'num' }, money(basis.amount, basis.currency)), el('span', { class: 'id' }, item.id.slice(0, 8))),
		basisLines(item, e),
		item.question ? el('pre', { class: 'question' }, item.question)
			: el('ul', { class: 'reasons' }, item.reasons.map(reasonItem)),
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
			showMessage($('approval-notice'), `${item.claimantId}의 ${basis.merchant ?? ''} 건을 ${approved ? '승인' : '반려'}했습니다. 결과: ${STATUS[claim.status]?.[0] ?? claim.status}`, 'ok');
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

// ---------- 카드사 ----------

const PRESETS = {
	taxi: { merchant: '카카오T', base: 18200, step: 100, time: '08:15' },
	dinner: { merchant: '한식당 소담 역삼점', base: 184000, step: 1000, time: '19:00' },
	lunch: { merchant: '김밥천국 강남점', base: 9000, step: 100, time: '12:10' },
	books: { merchant: '교보문고 광화문점', base: 28000, step: 100, time: '14:00' },
};

function newApprovalNo() {
	const now = new Date();
	const stamp = `${now.getFullYear()}${pad2(now.getMonth() + 1)}${pad2(now.getDate())}${pad2(now.getHours())}${pad2(now.getMinutes())}${pad2(now.getSeconds())}`;
	return `AP${stamp}${Math.floor(Math.random() * 1000).toString().padStart(3, '0')}`;
}

// 금액을 조금씩 바꿔 같은 프리셋을 다시 눌러도 서로 다른 승인 내역이 되게 한다.
function fillPreset(name) {
	const preset = PRESETS[name];
	const form = $('issuer-form');
	form.merchant.value = preset.merchant;
	form.amount.value = String(preset.base + preset.step * Math.floor(Math.random() * 9));
	form.currency.value = 'KRW';
	form.approvedAt.value = `${lastWeekday()}T${preset.time}`;
	form.approvalNo.value = newApprovalNo();
}
for (const button of document.querySelectorAll('[data-preset]')) {
	button.addEventListener('click', () => fillPreset(button.dataset.preset));
}

const sentApprovals = [];
const SENT_OUTCOME = { 201: ['신규(201)', 'ok'], 200: ['재전송(200)', 'neutral'] };

function renderIssuerSent() {
	const box = $('issuer-sent');
	if (!sentApprovals.length) {
		box.replaceChildren(el('p', { class: 'empty' }, '아직 보낸 승인 내역이 없습니다. 왼쪽 폼에서 전송해 보세요.'));
		return;
	}
	box.replaceChildren(el('ul', { class: 'claim-list' }, sentApprovals.map((entry) => {
		const [label, tone] = entry.outcome;
		return el('li', { class: 'sent-row' },
			el('span', { class: `status tone-${tone}` }, label),
			el('span', { class: 'merchant' }, `${entry.body.employeeId} · ${entry.body.merchant}`),
			el('span', { class: 'amount' }, money(entry.body.amount, entry.body.currency)),
			el('span', { class: 'when' }, `${when(entry.body.approvedAt)} · `, el('span', { class: 'id' }, entry.body.approvalNo)));
	})));
}

function issuerFormBody() {
	const form = $('issuer-form');
	const amountText = form.amount.value.trim().replace(/,/g, '');
	const approvedAt = form.approvedAt.value;
	if (!form.merchant.value.trim() || !amountText || !approvedAt || !form.approvalNo.value.trim() || !form.currency.value.trim()) {
		throw new ApiError(0, { detail: '가맹점, 금액, 통화, 승인 시각, 승인번호를 모두 입력해 주세요.' });
	}
	const amount = Number(amountText);
	if (!Number.isFinite(amount)) throw new ApiError(0, { detail: '금액은 숫자로 입력해 주세요.' });
	return {
		approvalNo: form.approvalNo.value.trim(),
		employeeId: form.employeeId.value,
		amount,
		currency: form.currency.value.trim().toUpperCase(),
		approvedAt: approvedAt.length === 16 ? `${approvedAt}:00` : approvedAt,
		merchant: form.merchant.value.trim(),
	};
}

// 서버가 설명 본문(ProblemDetail의 detail)을 주면 그대로 쓰고, 상태만 오면 상태별 안내를 쓴다.
function issuerErrorText(error) {
	const detail = error.problem?.detail;
	switch (error.status) {
		case 400: return `입력값이 올바르지 않아 거절됐습니다(400). ${detail ?? 'KRW는 정수 금액만, 통화는 3글자 코드, 승인 시각은 미래일 수 없습니다.'}`;
		case 409: return `같은 승인번호에 다른 내용이라 거절됐습니다(409). ${detail ?? '같은 승인번호는 처음 보낸 내용과 똑같을 때만 다시 보낼 수 있습니다.'}`;
		case 422: return `직원을 찾을 수 없어 거절됐습니다(422). ${detail ?? ''}`;
		default: return `전송하지 못했습니다${error.status ? `(${error.status})` : ''}: ${error.message}`;
	}
}

async function sendApproval(body) {
	const submit = $('issuer-submit');
	const resend = $('issuer-resend');
	setBusy(submit, true);
	resend.disabled = true;
	showMessage($('issuer-result'), '');
	try {
		const response = await api('/api/card-feed/approvals', { method: 'POST', body });
		const stored = await response.json();
		const created = response.status === 201;
		sentApprovals.unshift({ body, outcome: SENT_OUTCOME[response.status] ?? [`성공(${response.status})`, 'ok'] });
		sentApprovals.splice(8);
		state.lastApproval = body;
		showMessage($('issuer-result'), created
			? `새 승인 내역으로 등록했습니다(201). 승인번호 ${stored.approvalNo}, ${stored.employeeId}, ${stored.merchant}, ${money(stored.amount, stored.currency)}. 이제 ${stored.employeeId} 계정에서 신청할 수 있습니다.`
			: `이미 받은 승인번호라 새로 만들지 않았습니다(200). 같은 내용이어서 오류 없이 처음 저장한 내역(${stored.merchant}, ${money(stored.amount, stored.currency)}, ${when(stored.approvedAt)})을 그대로 돌려줬습니다.`,
		created ? 'ok' : 'info');
		if (created) $('issuer-form').approvalNo.value = newApprovalNo();
	} catch (error) {
		showMessage($('issuer-result'), issuerErrorText(error));
	} finally {
		setBusy(submit, false);
		$('issuer-resend').disabled = !state.lastApproval;
		renderIssuerSent();
	}
}

$('issuer-form').addEventListener('submit', async (event) => {
	event.preventDefault();
	if ($('issuer-submit').disabled) return;
	let body;
	try {
		body = issuerFormBody();
	} catch (error) {
		showMessage($('issuer-result'), error.message);
		return;
	}
	await sendApproval(body);
});

$('issuer-resend').addEventListener('click', () => {
	if (state.lastApproval && !$('issuer-submit').disabled) sendApproval(state.lastApproval);
});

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
	Object.assign(state, { user: saved.user, auth: saved.auth, isManager: saved.isManager, isIssuer: saved.isIssuer === true });
	enterApp();
}
