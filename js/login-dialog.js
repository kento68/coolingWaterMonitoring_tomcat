// 共通ヘッダーで担当者選択とPIN入力を行う。PINは送信後に破棄する。
'use strict';

/** 担当者一覧をダイアログ内で開閉し、確定した選択を1行のボタンに表示する。 */
function setHeaderLoginList(open) {
    const select = $('headerLoginId');
    const choice = $('headerLoginChoice');
    select.hidden = !open;
    choice.setAttribute('aria-expanded', String(open));
    choice.textContent = select.selectedOptions[0]?.textContent || '担当者を選択してください';
    if (open) select.focus();
}

function openLogin() {
    const dialog = $('loginDialog');
    if (!dialog || dialog.open) return;
    dialog.showModal();
    loadHeaderLoginChoices();
}

// ダイアログを閉じずに一覧取得をやり直せる。取得前の担当者とCSRFは再利用しない。
async function loadHeaderLoginChoices() {
    const dialog = $('loginDialog');
    const retry = $('retryHeaderLogin');
    const form = $('headerLoginForm');
    const select = $('headerLoginId');
    const message = $('headerLoginMessage');
    const button = $('headerLoginSubmit');
    const pin = $('headerLoginPin');
    form.reset();
    const prompt = new Option('担当者を選択してください', '', true, true);
    prompt.hidden = true;
    select.replaceChildren(prompt);
    button.disabled = true;
    select.disabled = $('headerLoginChoice').disabled = true;
    setHeaderLoginList(false);
    pin.disabled = true;
    retry.hidden = true;
    form.elements.csrf.value = '';
    message.textContent = '担当者一覧を取得中…';
    try {
        const response = await fetch('Login', {
            headers: { Accept: 'application/json' },
            signal: AbortSignal.timeout(15000)
        });
        if (response.redirected) {
            location.replace('./');
            return;
        }
        const data = await response.json();
        if (!response.ok) throw Error(data.error);
        for (const user of data.users)
            select.add(new Option(user.userid + ' / ' + user.name, user.userid));
        form.elements.csrf.value = data.csrf;
        button.disabled = !data.users.length;
        select.disabled = pin.disabled = button.disabled;
        retry.hidden = !button.disabled;
        message.textContent = data.users.length ? '' : '選択可能な担当者がいません。';
        $('headerLoginChoice').disabled = select.disabled;
        if (dialog.open && !select.disabled) $('headerLoginChoice').focus();
    } catch (error) {
        retry.hidden = false;
        message.textContent = error.message && !/JSON|fetch|timed out/i.test(error.message)
            ? error.message : '担当者一覧を取得できません。通信状態を確認して再取得してください。';
    }
}

if ($('headerLogin')) {
    const picker = $('headerLoginId');
    const choice = $('headerLoginChoice');
    choice.onclick = () => setHeaderLoginList(picker.hidden);
    const confirmChoice = () => {
        if (!picker.value) return;
        setHeaderLoginList(false);
        $('headerLoginPin').focus();
    };
    picker.addEventListener('click', event => { if (event.target.tagName === 'OPTION' || event.clientX < picker.getBoundingClientRect().left + picker.clientWidth) confirmChoice(); });
    picker.addEventListener('keydown', event => {
        if (event.key === 'Enter' || event.key === 'Escape') {
            event.preventDefault();
            if (event.key === 'Enter') confirmChoice();
            else {
                setHeaderLoginList(false);
                choice.focus();
            }
        }
    });
    $('headerLogin').addEventListener('click', openLogin);
    $('closeLogin').addEventListener('click', () => $('loginDialog').close());
    $('loginDialog').addEventListener('close', () => { $('headerLoginPin').value = ''; });
    $('headerLoginForm').addEventListener('submit', async event => {
        event.preventDefault();
        const form = event.currentTarget;
        const pin = $('headerLoginPin');
        const button = $('headerLoginSubmit');
        const message = $('headerLoginMessage');
        // 全角ASCIIを半角へ寄せる。照合ではサーバー側でも正規化し、先頭の0を維持する。
        if (!picker.value) {
            setHeaderLoginList(true);
            message.textContent = '担当者を選択してください。';
            return;
        }
        const normalized = pin.value.replace(/[！-～]/g, c => String.fromCharCode(c.charCodeAt(0) - 0xFEE0))
            .replace(/　/g, ' ').trim();
        if (!/^[^<>"'`\\;&|\x00-\x1f\x7f]{3,4}$/u.test(normalized)) {
            message.textContent = 'PINは3～4文字で入力してください。';
            return;
        }
        pin.value = normalized;
        const body = new URLSearchParams(new FormData(form));
        pin.value = '';
        button.disabled = true;
        try {
            const response = await fetch(form.action, {
                method: 'POST',
                headers: { Accept: 'application/json' },
                body,
                signal: AbortSignal.timeout(15000)
            });
            if (response.status === 204) {
                location.replace('./');
                return;
            }
            const data = await response.json();
            message.textContent = data.error || 'ログインできませんでした。';
        } catch {
            message.textContent = 'ログインを完了できません。閉じてもう一度お試しください。';
        } finally {
            button.disabled = false;
            if ($('loginDialog').open) pin.focus();
        }
    });
}
