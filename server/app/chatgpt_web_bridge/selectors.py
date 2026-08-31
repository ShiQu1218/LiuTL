"""ChatGPT-specific URLs and DOM selectors kept behind one maintenance boundary."""

import re

CHATGPT_TEMPORARY_CHAT_URL = "https://chatgpt.com/?temporary-chat=true"

COMPOSER_SELECTOR = ", ".join(
    (
        '[data-testid="prompt-textarea"]',
        "#prompt-textarea",
        '[contenteditable="true"][data-lexical-editor="true"]',
    )
)
SEND_BUTTON_SELECTOR = '[data-testid="send-button"]'
STOP_BUTTON_SELECTOR = '[data-testid="stop-button"]'
COMPLETION_ACTION_SELECTOR = 'button[data-testid="copy-turn-action-button"]'
ASSISTANT_TURN_SELECTOR = ", ".join(
    (
        '[data-testid^="conversation-turn-"][data-turn="assistant"]',
        '[data-testid^="conversation-turn-"][data-message-author-role="assistant"]',
        '[data-testid^="conversation-turn-"]:has([data-message-author-role="assistant"])',
    )
)
RESPONSE_CONTENT_SELECTOR = ", ".join(
    (
        '[data-message-author-role="assistant"] .markdown',
        '[data-message-author-role="assistant"] .prose',
        ".markdown",
        ".prose",
        '[data-message-author-role="assistant"]',
    )
)
ALERT_SELECTOR = '[role="alert"], [role="dialog"]'
LOGIN_REQUIRED_SELECTOR = ", ".join(
    (
        'a[href*="/auth/login"]',
        'button[data-testid="login-button"]',
    )
)
VERIFICATION_CHALLENGE_SELECTOR = ", ".join(
    (
        "#challenge-running",
        "#challenge-stage",
        "form#challenge-form",
    )
)
TEMPORARY_CHAT_DIALOG_SELECTOR = '[role="dialog"]'
TEMPORARY_CHAT_DIALOG_TEXT_PATTERN = re.compile(
    r"not in history|temporary chat|記錄|记录|暫時聊天|临时聊天",
    re.IGNORECASE,
)
TEMPORARY_CHAT_CONTINUE_SELECTOR = "button"
