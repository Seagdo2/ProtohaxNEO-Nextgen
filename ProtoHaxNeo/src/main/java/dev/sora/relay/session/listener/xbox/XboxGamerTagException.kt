package dev.sora.relay.session.listener.xbox

/**
 * 账号尚未注册 Xbox 玩家代号（Gamertag）时，SISU 会返回补填网页。
 */
class XboxGamerTagException(val sisuStartUrl: String)
	: IllegalStateException("该微软账号还没有 Xbox 玩家代号（Gamertag）。请先在浏览器打开以下链接完成 Xbox 档案创建，然后回到应用重试登录：$sisuStartUrl")