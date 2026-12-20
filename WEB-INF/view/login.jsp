<%@ page contentType="text/html; charset=UTF-8" pageEncoding="UTF-8" import="dao.LoginOptions,java.util.List,util.Inputs" %>
<%
// 一覧は有効な担当者のID・氏名だけを参照する。PINの照合はLogin Servletと既存認証CALLで行う。
response.setHeader("Cache-Control", "no-store");
List<LoginOptions.Choice> choices = java.util.Collections.emptyList();
String listMessage = "";
if (!request.isSecure() && !java.util.Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1").contains(request.getRemoteAddr())) {
    listMessage = "HTTPSで接続してください。";
} else {
    try {
        choices = LoginOptions.load();
        if (choices.isEmpty()) listMessage = "選択可能なﾕｰｻﾞｰがいません。管理者へ確認してください。";
    } catch (Exception ex) {
        application.log("CWM login choices unavailable: " + ex.getClass().getSimpleName());
        listMessage = "ﾕｰｻﾞｰ一覧を取得できません。再読込してください。";
    }
}
String selectedId = request.getParameter("name");
boolean available = listMessage.isEmpty() && !choices.isEmpty();
%>
<!DOCTYPE html>
<html lang="ja"><head><meta charset="UTF-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>冷却水見える化 ﾛｸﾞｲﾝ</title>
<link rel="stylesheet" href="${pageContext.request.contextPath}/css/app-common.css?v=20261218-v096dev">
<link rel="stylesheet" href="${pageContext.request.contextPath}/css/control-room.css?v=20261218-v096dev">
<link rel="stylesheet" href="${pageContext.request.contextPath}/css/login.css?v=20261218-v096dev">
<link rel="stylesheet" href="${pageContext.request.contextPath}/css/monitor-theme.css?v=098-ui">
<script>
    // 本画面を直接開いた場合も、監視画面に保存したテーマを使用する。
    try {
        document.documentElement.dataset.scadaTheme = localStorage.getItem('cwm.light') === 'true' ? 'light' : 'dark';
    } catch (error) {
        document.documentElement.dataset.scadaTheme = 'dark';
    }
</script>
</head>
<body class="login-page">
<header><h1>冷却水見える化</h1></header>
<div class="login-stage"><main class="login-card"><h2>担当者ﾛｸﾞｲﾝ</h2>
<p class="login-message" role="alert"><%=Inputs.html(request.getAttribute("message"))%></p>
<p class="login-message" role="alert"><%=Inputs.html(listMessage)%></p>
<%-- nameは共通マスタのuserid、passは文字列PIN、csrfはセッション発行値。PINは再表示しない。 --%>
<form method="post" action="${pageContext.request.contextPath}/Login" id="loginForm">
<input type="hidden" name="csrf" value="<%=Inputs.html(session.getAttribute("csrfToken"))%>">
<label for="loginId">ﾕｰｻﾞｰID（必須）</label>
<select id="loginId" name="name" autocomplete="username" required <%=available ? "" : "disabled"%>>
<option value="">担当者を選択してください</option>
<% for (LoginOptions.Choice choice : choices) { %>
<option value="<%=Inputs.html(choice.userid())%>" <%=choice.userid().equals(selectedId) ? "selected" : ""%>><%=Inputs.html(choice.userid())%> / <%=Inputs.html(choice.name())%></option>
<% } %>
</select>
<label for="loginPin">PIN（必須・3～4文字）</label>
<input id="loginPin" name="pass" type="password" autocomplete="current-password" required minlength="3" maxlength="4" <%=available ? "" : "disabled"%>>
<button class="primary" type="submit" <%=available ? "" : "disabled"%>>ﾛｸﾞｲﾝ</button>
</form>
<p class="login-note">日報ｱﾌﾟﾘと同じ担当者・PINで認証します。</p>
</main></div>
<%@ include file="/footer.jsp" %>
</body></html>
