(function () {
    "use strict";

    // Scrolling over a focused number field must not alter its value.
    document.addEventListener("wheel", function (event) {
        const target = event.target;
        if (target instanceof HTMLInputElement && target.type === "number" && document.activeElement === target) {
            event.preventDefault();
            target.blur();
        }
    }, { passive: false });
})();

// One-time codes are digits only. Applies to every OTP box on every page:
// inputs with autocomplete="one-time-code", class "wd-otp-input" or data-otp.
// Letters and symbols are blocked while typing, removed when pasting or
// autofilled, and the value always stays a string so leading zeros are kept.
// The server checks the same rule again (exactly 6 digits).
(function () {
    "use strict";

    function isOtpInput(el) {
        return el instanceof HTMLInputElement
            && (el.autocomplete === "one-time-code"
                || el.classList.contains("wd-otp-input")
                || el.hasAttribute("data-otp"));
    }

    function maxLen(el) {
        return el.maxLength > 0 ? el.maxLength : 6;
    }

    function digitsOnly(text) {
        return String(text == null ? "" : text).replace(/[^0-9]/g, "");
    }

    function insertDigits(el, digits) {
        const start = el.selectionStart == null ? el.value.length : el.selectionStart;
        const end = el.selectionEnd == null ? el.value.length : el.selectionEnd;
        const room = maxLen(el) - (el.value.length - (end - start));
        const piece = digits.slice(0, Math.max(0, room));
        el.value = el.value.slice(0, start) + piece + el.value.slice(end);
        const caret = start + piece.length;
        try { el.setSelectionRange(caret, caret); } catch (e) { /* ignore */ }
        el.dispatchEvent(new Event("input", { bubbles: true }));
    }

    function prepare(el) {
        if (el.dataset.otpReady) return;
        el.dataset.otpReady = "1";
        el.setAttribute("inputmode", "numeric");
        el.setAttribute("pattern", "[0-9]*");
        if (!(el.maxLength > 0)) el.maxLength = 6;
    }

    function prepareAll(root) {
        (root || document).querySelectorAll(
            'input[autocomplete="one-time-code"], input.wd-otp-input, input[data-otp]'
        ).forEach(prepare);
    }

    // Typing: refuse any character that is not a digit.
    document.addEventListener("beforeinput", function (event) {
        const el = event.target;
        if (!isOtpInput(el)) return;
        if (event.inputType && event.inputType.indexOf("insert") === 0
                && event.inputType !== "insertFromPaste"
                && event.data != null && /[^0-9]/.test(event.data)) {
            event.preventDefault();
        }
    }, true);

    document.addEventListener("keypress", function (event) {
        const el = event.target;
        if (!isOtpInput(el) || event.ctrlKey || event.metaKey || event.altKey) return;
        if (event.key && event.key.length === 1 && /[^0-9]/.test(event.key)) {
            event.preventDefault();
        }
    }, true);

    // Pasting "Your code is 012 345." keeps just "012345".
    document.addEventListener("paste", function (event) {
        const el = event.target;
        if (!isOtpInput(el)) return;
        const data = event.clipboardData || window.clipboardData;
        if (!data) return;
        event.preventDefault();
        insertDigits(el, digitsOnly(data.getData("text")));
    }, true);

    // Safety net for drag-and-drop, autofill and anything else.
    document.addEventListener("input", function (event) {
        const el = event.target;
        if (!isOtpInput(el)) return;
        const clean = digitsOnly(el.value).slice(0, maxLen(el));
        if (clean !== el.value) el.value = clean;
    }, true);

    if (document.readyState === "loading") {
        document.addEventListener("DOMContentLoaded", function () { prepareAll(); });
    } else {
        prepareAll();
    }
})();
