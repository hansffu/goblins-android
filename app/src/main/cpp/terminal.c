#include <ghostty/vt.h>
#include <jni.h>
#include <stdlib.h>
#include <string.h>

#define JNI(name) Java_io_github_hansffu_goblins_NativeTerminal_##name
#define INSTANCE JNIEnv *env, jobject self __attribute__((unused))
#define OK(expr) ((expr) == GHOSTTY_SUCCESS)

typedef struct {
    GhosttyTerminal vt;
    GhosttyRenderState state;
    GhosttyRenderStateRowIterator rows;
    GhosttyRenderStateRowCells cells;
    GhosttyKeyEncoder encoder;
    GhosttyMouseEncoder mouse;
    GhosttyMouseEvent wheel;
    uint8_t *reply;
    size_t used, capacity;
    bool failed;
} Terminal;

static void fail(JNIEnv *env, const char *message) {
    if (!(*env)->ExceptionCheck(env))
        (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/IllegalStateException"), message);
}

static jbyteArray bytes(JNIEnv *env, const uint8_t *data, size_t len) {
    jbyteArray result = (*env)->NewByteArray(env, len);
    if (result && len) (*env)->SetByteArrayRegion(env, result, 0, len, (const jbyte *)data);
    return result;
}

// Ghostty can issue multiple synchronous query replies per write.
static void reply(GhosttyTerminal vt, void *userdata, const uint8_t *data, size_t len) {
    (void)vt;
    Terminal *t = userdata;
    if (!len || t->failed) return;
    if (len > INT32_MAX - t->used) {
        t->failed = true;
        return;
    }
    if (t->used + len > t->capacity) {
        size_t capacity = (t->used + len) * 2;
        uint8_t *buffer = realloc(t->reply, capacity);
        if (!buffer) {
            t->failed = true;
            return;
        }
        t->reply = buffer;
        t->capacity = capacity;
    }
    memcpy(t->reply + t->used, data, len);
    t->used += len;
}

static void release(Terminal *t) {
    if (!t) return;
    ghostty_mouse_event_free(t->wheel);
    ghostty_mouse_encoder_free(t->mouse);
    ghostty_key_encoder_free(t->encoder);
    ghostty_render_state_row_cells_free(t->cells);
    ghostty_render_state_row_iterator_free(t->rows);
    ghostty_render_state_free(t->state);
    ghostty_terminal_free(t->vt);
    free(t->reply);
    free(t);
}

static bool resize(Terminal *t, jint cols, jint rows) {
    return cols > 0 && rows > 0 && cols <= UINT16_MAX && rows <= UINT16_MAX &&
        OK(ghostty_terminal_resize(t->vt, cols, rows, 0, 0));
}

JNIEXPORT jlong JNICALL JNI(create)(INSTANCE, jbyteArray snapshot, jint cols, jint rows) {
    Terminal *t = calloc(1, sizeof(*t));
    if (!t || cols <= 0 || rows <= 0 || cols > UINT16_MAX || rows > UINT16_MAX) goto error;
    jsize len = (*env)->GetArrayLength(env, snapshot);
    if (len) {
        jbyte *data = (*env)->GetByteArrayElements(env, snapshot, NULL);
        if (!data) goto error;
        GhosttySnapshotDecoder decoder = NULL;
        bool valid = OK(ghostty_snapshot_decoder_new_buf(NULL, &decoder, (uint8_t *)data, len)) &&
                     OK(ghostty_snapshot_decoder_decode(decoder, &t->vt));
        ghostty_snapshot_decoder_free(decoder);
        (*env)->ReleaseByteArrayElements(env, snapshot, data, JNI_ABORT);
        if (!valid) {
            (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/IllegalArgumentException"),
                             "Invalid terminal snapshot");
            release(t);
            return 0;
        }
    } else if (!OK(ghostty_terminal_new(NULL, &t->vt, cols, rows))) goto error;

    size_t history = 16 * 1024 * 1024;
    GhosttyColorRgb bg = {8, 11, 9}, fg = {230, 230, 230};
    if (!OK(ghostty_terminal_set(t->vt, GHOSTTY_TERMINAL_OPT_SCROLLBACK_MAX_BYTES, &history)) ||
        !OK(ghostty_terminal_set(t->vt, GHOSTTY_TERMINAL_OPT_COLOR_BACKGROUND, &bg)) ||
        !OK(ghostty_terminal_set(t->vt, GHOSTTY_TERMINAL_OPT_COLOR_FOREGROUND, &fg)) ||
        (len && !resize(t, cols, rows)) ||
        !OK(ghostty_terminal_set(t->vt, GHOSTTY_TERMINAL_OPT_USERDATA, t)) ||
        !OK(ghostty_terminal_set(t->vt, GHOSTTY_TERMINAL_OPT_WRITE_PTY, reply)) ||
        !OK(ghostty_render_state_new(NULL, &t->state)) ||
        !OK(ghostty_render_state_row_iterator_new(NULL, &t->rows)) ||
        !OK(ghostty_render_state_row_cells_new(NULL, &t->cells)) ||
        !OK(ghostty_mouse_encoder_new(NULL, &t->mouse)) ||
        !OK(ghostty_mouse_event_new(NULL, &t->wheel)) ||
        !OK(ghostty_key_encoder_new(NULL, &t->encoder))) goto error;
    return (jlong)(intptr_t)t;
error:
    release(t);
    fail(env, "Cannot initialize terminal");
    return 0;
}

JNIEXPORT void JNICALL JNI(destroy)(INSTANCE, jlong handle) {
    (void)env;
    release((Terminal *)(intptr_t)handle);
}

JNIEXPORT jbyteArray JNICALL JNI(write)(INSTANCE, jlong handle, jbyteArray input) {
    Terminal *t = (Terminal *)(intptr_t)handle;
    jsize len = (*env)->GetArrayLength(env, input);
    jbyte *data = (*env)->GetByteArrayElements(env, input, NULL);
    if (!data) return NULL;
    t->used = 0;
    ghostty_terminal_vt_write(t->vt, (uint8_t *)data, len);
    (*env)->ReleaseByteArrayElements(env, input, data, JNI_ABORT);
    if (t->failed) {
        fail(env, "Cannot buffer terminal replies");
        return NULL;
    }
    return bytes(env, t->reply, t->used);
}

JNIEXPORT jbyteArray JNICALL JNI(resizeGrid)(INSTANCE, jlong handle, jint cols, jint rows) {
    Terminal *t = (Terminal *)(intptr_t)handle;
    t->used = 0;
    if (!resize(t, cols, rows) || t->failed) {
        fail(env, "Cannot resize terminal");
        return NULL;
    }
    return bytes(env, t->reply, t->used);
}

// A fullscreen application owns its history only when it requests mouse input.
// Check again during encoding: a queued gesture can outlive the screen it saw.
static bool accepts_wheel(Terminal *t) {
    GhosttyTerminalScreen screen;
    bool tracking;
    return OK(ghostty_terminal_get(t->vt, GHOSTTY_TERMINAL_DATA_ACTIVE_SCREEN, &screen)) &&
        screen == GHOSTTY_TERMINAL_SCREEN_ALTERNATE &&
        OK(ghostty_terminal_get(t->vt, GHOSTTY_TERMINAL_DATA_MOUSE_TRACKING, &tracking)) && tracking;
}

JNIEXPORT jbyteArray JNICALL JNI(encodeWheel)(INSTANCE, jlong handle, jint lines, jint col,
                                            jint row, jint width, jint height) {
    Terminal *t = (Terminal *)(intptr_t)handle;
    uint16_t cols, rows;
    if (!accepts_wheel(t) || !lines || width <= 0 || height <= 0 ||
        !OK(ghostty_terminal_get(t->vt, GHOSTTY_TERMINAL_DATA_COLS, &cols)) ||
        !OK(ghostty_terminal_get(t->vt, GHOSTTY_TERMINAL_DATA_ROWS, &rows)) ||
        col < 0 || col >= cols || row < 0 || row >= rows) return bytes(env, NULL, 0);

    GhosttyMouseEncoderSize size = {
        .size = sizeof(size), .cell_width = width, .cell_height = height,
        .screen_width = cols * width, .screen_height = rows * height,
    };
    GhosttyMousePosition pos = { (col + 0.5f) * width, (row + 0.5f) * height };
    GhosttyMouseButton button = lines > 0 ? GHOSTTY_MOUSE_BUTTON_FOUR : GHOSTTY_MOUSE_BUTTON_FIVE;
    uint8_t buffer[64 * 12];
    size_t len = 0;
    if (!OK(ghostty_mouse_encoder_set_from_terminal(t->mouse, t->vt)) ||
        !OK(ghostty_mouse_encoder_set(t->mouse, GHOSTTY_MOUSE_ENCODER_OPT_SIZE, &size)) ||
        !OK(ghostty_mouse_event_set_action(t->wheel, GHOSTTY_MOUSE_ACTION_PRESS)) ||
        !OK(ghostty_mouse_event_set_button(t->wheel, button)) ||
        !OK(ghostty_mouse_event_set_position(t->wheel, pos)) ||
        !OK(ghostty_mouse_encoder_encode(t->mouse, t->wheel, buffer, 64, &len)))
        return bytes(env, NULL, 0);

    // Batch notches in one SSH write and limit bursts from fast flings.
    int count = lines > 12 || lines < -12 ? 12 : abs(lines);
    for (int i = 1; i < count; i++) memcpy(buffer + i * len, buffer, len);
    return bytes(env, buffer, len * count);
}

JNIEXPORT void JNICALL JNI(scrollViewport)(INSTANCE, jlong handle, jint lines) {
    Terminal *t = (Terminal *)(intptr_t)handle;
    GhosttyTerminalScrollViewport scroll = {.tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_BOTTOM};
    if (lines != INT32_MIN) {
        scroll.tag = GHOSTTY_TERMINAL_SCROLL_VIEWPORT_DELTA;
        scroll.value.delta = -lines;
    }
    if (!OK(ghostty_terminal_scroll_viewport(t->vt, scroll))) fail(env, "Cannot scroll terminal");
}

JNIEXPORT jbyteArray JNICALL JNI(encodePaste)(INSTANCE, jlong handle, jbyteArray input) {
    Terminal *t = (Terminal *)(intptr_t)handle;
    GhosttyTerminalModeConfig mode = {.mode = GHOSTTY_MODE_BRACKETED_PASTE};
    jsize len = (*env)->GetArrayLength(env, input);
    jbyte *data = (*env)->GetByteArrayElements(env, input, NULL);
    if (!data) return NULL;
    size_t capacity = (size_t)len + 12; // CSI 200~ and CSI 201~
    uint8_t *buffer = malloc(capacity);
    size_t written;
    bool success = buffer && OK(ghostty_terminal_get(t->vt, GHOSTTY_TERMINAL_DATA_MODE, &mode)) &&
        OK(ghostty_paste_encode((char *)data, len, mode.value, buffer, capacity, &written));
    (*env)->ReleaseByteArrayElements(env, input, data, JNI_ABORT);
    jbyteArray result = success ? bytes(env, buffer, written) : NULL;
    free(buffer);
    if (!success) fail(env, "Cannot encode paste");
    return result;
}

JNIEXPORT jbyteArray JNICALL JNI(encodeKey)(INSTANCE, jlong handle, jstring name, jboolean ctrl) {
    Terminal *t = (Terminal *)(intptr_t)handle;
    static const struct { const char *name; GhosttyKey key; } special[] = {
        {"PageUp", GHOSTTY_KEY_PAGE_UP}, {"PageDown", GHOSTTY_KEY_PAGE_DOWN},
        {"Up", GHOSTTY_KEY_ARROW_UP}, {"Down", GHOSTTY_KEY_ARROW_DOWN},
        {"Left", GHOSTTY_KEY_ARROW_LEFT}, {"Right", GHOSTTY_KEY_ARROW_RIGHT},
        {"Enter", GHOSTTY_KEY_ENTER}, {"Tab", GHOSTTY_KEY_TAB}, {"ShiftTab", GHOSTTY_KEY_TAB},
        {"Backspace", GHOSTTY_KEY_BACKSPACE}, {"Escape", GHOSTTY_KEY_ESCAPE},
    };
    const char *str = (*env)->GetStringUTFChars(env, name, NULL);
    if (!str) return NULL;
    GhosttyMods mods = ctrl ? GHOSTTY_MODS_CTRL : 0;
    if (!strcmp(str, "ShiftTab")) mods |= GHOSTTY_MODS_SHIFT;
    GhosttyKey key = GHOSTTY_KEY_UNIDENTIFIED;
    for (size_t i = 0; i < sizeof(special) / sizeof(*special); i++)
        if (!strcmp(str, special[i].name)) key = special[i].key;

    uint8_t c = strlen(str) == 1 ? str[0] : 0;
    (*env)->ReleaseStringUTFChars(env, name, str);
    if (c >= 'A' && c <= 'Z') c += 'a' - 'A';
    if (c >= 'a' && c <= 'z') key = GHOSTTY_KEY_A + (c - 'a');
    if (c >= '0' && c <= '9') key = GHOSTTY_KEY_DIGIT_0 + (c - '0');
    if (c == ' ') key = GHOSTTY_KEY_SPACE;
    if (!c && key == GHOSTTY_KEY_UNIDENTIFIED) return bytes(env, NULL, 0);

    GhosttyKeyEvent event = NULL;
    uint8_t buffer[128];
    size_t written;
    bool success = OK(ghostty_key_event_new(NULL, &event)) &&
        OK(ghostty_key_event_set_action(event, GHOSTTY_KEY_ACTION_PRESS)) &&
        OK(ghostty_key_event_set_key(event, key)) &&
        OK(ghostty_key_event_set_mods(event, mods)) &&
        OK(ghostty_key_event_set_unshifted_codepoint(event, c)) &&
        (!c || OK(ghostty_key_event_set_utf8(event, (GhosttyString){&c, 1}))) &&
        OK(ghostty_key_encoder_set_from_terminal(t->encoder, t->vt)) &&
        OK(ghostty_key_encoder_encode(t->encoder, event, buffer, sizeof(buffer), &written));
    ghostty_key_event_free(event);
    if (!success) {
        fail(env, "Cannot encode terminal key");
        return NULL;
    }
    return bytes(env, buffer, written);
}

static jint argb(GhosttyColorRgb rgb) {
    return 0xff000000u | (rgb.r << 16) | (rgb.g << 8) | rgb.b;
}

#define CELL(field, out) ghostty_render_state_row_cells_get(t->cells, \
    GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_##field, out)
#define STATE(field, out) ghostty_render_state_get(t->state, GHOSTTY_RENDER_STATE_DATA_##field, out)

JNIEXPORT jintArray JNICALL JNI(render)(INSTANCE, jlong handle) {
    Terminal *t = (Terminal *)(intptr_t)handle;
    GhosttyRenderStateCursor cursor = {.size = sizeof(cursor)};
    GhosttyRenderStateColors colors = {.size = sizeof(colors)};
    uint16_t cols, rows;
    bool bottom;
    jint *data = NULL;
    if (!OK(ghostty_render_state_update(t->state, t->vt)) ||
        !OK(STATE(COLS, &cols)) || !OK(STATE(ROWS, &rows)) ||
        !OK(STATE(CURSOR, &cursor)) || !OK(STATE(COLORS, &colors)) ||
        !OK(STATE(ROW_ITERATOR, &t->rows)) ||
        !OK(ghostty_terminal_get(t->vt, GHOSTTY_TERMINAL_DATA_VIEWPORT_ACTIVE, &bottom))) goto error;

    // NativeTerminal.frame reads six header ints, then six ints per cell
    // followed by the grapheme's Unicode codepoints (including the base).
    size_t used = 6, capacity = used + (size_t)cols * rows * 7;
    if (capacity > INT32_MAX) goto error;
    data = malloc(capacity * sizeof(*data));
    if (!data) goto error;
    data[0] = cols;
    data[1] = rows;
    data[2] = cursor.visible && cursor.viewport_has_value ? cursor.viewport_x : -1;
    data[3] = data[2] >= 0 ? cursor.viewport_y : -1;
    data[4] = bottom;
    data[5] = accepts_wheel(t);

    int y = -1;
    while (ghostty_render_state_row_iterator_next(t->rows)) {
        y++;
        if (!OK(ghostty_render_state_row_get(t->rows, GHOSTTY_RENDER_STATE_ROW_DATA_CELLS,
                                             &t->cells))) goto error;
        int x = -1;
        while (ghostty_render_state_row_cells_next(t->cells)) {
            x++;
            GhosttyStyle style;
            uint32_t length;
            if (!OK(CELL(STYLE, &style)) || !OK(CELL(GRAPHEMES_LEN, &length))) goto error;
            GhosttyColorRgb fg, bg;
            if (!OK(CELL(FG_COLOR, &fg))) fg = colors.foreground;
            if (!OK(CELL(BG_COLOR, &bg))) bg = colors.background;
            bool inverse = style.flags & GHOSTTY_STYLE_FLAG_INVERSE;
            bool underline = GHOSTTY_STYLE_UNDERLINE(style) != 0;
            if (style.flags & GHOSTTY_STYLE_FLAG_INVISIBLE) {
                length = 0;
                underline = false;
            }
            jint background = argb(inverse ? fg : bg);
            if (!length && !underline && background == (jint)0xff080b09) continue;
            if (used + 6 + length > capacity) {
                capacity = (used + 6 + length) * 2;
                if (capacity > INT32_MAX) goto error;
                jint *larger = realloc(data, capacity * sizeof(*data));
                if (!larger) goto error;
                data = larger;
            }
            data[used++] = x;
            data[used++] = y;
            data[used++] = argb(inverse ? bg : fg);
            data[used++] = background;
            data[used++] = (style.flags & GHOSTTY_STYLE_FLAG_BOLD ? 1 : 0) | (underline ? 2 : 0);
            data[used++] = length;
            if (length) {
                GhosttyCodepointBuffer text = {.ptr = (uint32_t *)(data + used), .cap = length};
                if (!OK(CELL(GRAPHEMES_BUF, &text))) goto error;
                used += length;
            }
        }
    }
    jintArray frame = (*env)->NewIntArray(env, used);
    if (frame) (*env)->SetIntArrayRegion(env, frame, 0, used, data);
    free(data);
    return frame;
error:
    free(data);
    fail(env, "Cannot render terminal");
    return NULL;
}
