package com.lunatv.app;

import android.annotation.SuppressLint;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Message;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.webkit.Profile;
import androidx.webkit.ProfileStore;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONObject;

import java.util.Collections;
import java.util.List;

public class MainActivity extends AppCompatActivity {

    private static final String LUNA_URL = "https://luna.amazon.com";

    static final String PREFS_NAME = "luna_tv";
    private static final String PREF_UA_MODE = "ua_mode";
    private static final String PREF_CONTROLLER_MODE = "controller_mode";
    private static final String PREF_ZOOM_MODE = "zoom_mode";

    private static final int CONTROLLER_MODE_AUTO = 0;
    private static final String[] CONTROLLER_MODE_NAMES = {
            "Auto (PlayStation default)",
            "Always Swapped (✕↔○, □↔△)",
            "Standard (Never Swap)",
    };

    // Zoom presets for Android TV panels where density scaling can make the
    // desktop Luna layout look oversized.
    private static final String[] ZOOM_MODE_NAMES = {
            "Auto (Fit 1920px)",
            "50% (Compact)",
            "67%",
            "75%",
            "85%",
            "100% (Native)",
    };
    private static final int[] ZOOM_SCALES = {0, 50, 67, 75, 85, 100};

    // Display modes: different sites serve different layouts per user-agent.
    // Desktop Chrome is the default; TV UAs get Luna's living-room layouts,
    // Mobile is a fallback for TVs that choke on the desktop layout.
    private static final String[] UA_MODE_NAMES = {
            "Desktop Chrome (default)",
            "Samsung TV (Tizen)",
            "LG TV (webOS)",
            "Mobile Chrome",
    };
    private static final String[] UA_STRINGS = {
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
            "Mozilla/5.0 (SMART-TV; Linux; Tizen 7.0) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) 94.0.4606.31/7.0 TV Safari/537.36",
            "Mozilla/5.0 (Web0S; Linux/SmartTV) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/108.0.5359.211 Safari/537.36 WebAppManager",
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
    };
    private static final int MODE_MOBILE = 3;

    // CSS layout viewport width forced for desktop/TV modes. TVs report high
    // densities, which otherwise gives Luna a ~960px viewport and oversized UI.
    private static final int DESKTOP_VIEWPORT_WIDTH = 1920;

    // Spoof the HTML5 Fullscreen API so Luna thinks we're already fullscreen.
    // Without this, Luna prompts the user to "go fullscreen" on every page load.
    private static final String FULLSCREEN_SPOOF_JS =
            "Object.defineProperty(document,'fullscreenElement',"
                    + "{get:function(){return document.documentElement;}});"
                    + "Object.defineProperty(document,'webkitFullscreenElement',"
                    + "{get:function(){return document.documentElement;}});"
                    + "Object.defineProperty(document,'webkitIsFullScreen',"
                    + "{get:function(){return true;}});"
                    + "Document.prototype.exitFullscreen=function(){return Promise.resolve();};"
                    + "Document.prototype.webkitExitFullscreen=function(){};"
                    + "Element.prototype.requestFullscreen=function(){return Promise.resolve();};"
                    + "Element.prototype.webkitRequestFullscreen=function(){};";

    // Forces a 1920px CSS layout viewport in desktop/TV modes so high-density
    // TV boxes (like Nvidia Shield reporting 960dp @ 2x) don't render zoomed in.
    private static final String VIEWPORT_1920_JS =
            "(function(){"
                    + "var m=document.querySelector('meta[name=\"viewport\"]');"
                    + "if(!m){m=document.createElement('meta');m.name='viewport';"
                    + "document.head&&document.head.appendChild(m);}"
                    + "if(m){m.setAttribute('content',"
                    + "'width=1920,initial-scale=1.0,maximum-scale=1.0,user-scalable=no');}"
                    + "})();";

    // Wraps navigator.getGamepads() so PlayStation face buttons are fixed
    // automatically (0<->1 Cross/Circle, 2<->3 Square/Triangle) in Auto mode,
    // or force-swapped/unswapped based on the user's Controller mode setting.
    private static String buildGamepadRemapJs(int mode) {
        return "(function(){"
                + "window.__lunaControllerMode=" + mode + ";"
                + "if(window.__lunaGamepadPatched||!navigator.getGamepads)return;"
                + "window.__lunaGamepadPatched=true;"
                + "var orig=navigator.getGamepads.bind(navigator);"
                + "var psRe=/PlayStation|DualShock|DualSense|Wireless Controller|054c/i;"
                + "function shouldSwap(gp){"
                + "var m=window.__lunaControllerMode;"
                + "if(m===1)return true;"
                + "if(m===2)return false;"
                + "return !!(gp&&gp.id&&psRe.test(gp.id));}"
                + "function cloneButton(b){"
                + "return {pressed:b.pressed,touched:b.touched,value:b.value};}"
                + "function wrapPad(gp){"
                + "if(!gp||!gp.buttons||gp.buttons.length<4||!shouldSwap(gp))return gp;"
                + "var btns=gp.buttons.map(cloneButton);"
                + "var t0=btns[0];btns[0]=btns[1];btns[1]=t0;"
                + "var t2=btns[2];btns[2]=btns[3];btns[3]=t2;"
                + "return {"
                + "axes:gp.axes,buttons:btns,connected:gp.connected,id:gp.id,"
                + "index:gp.index,mapping:gp.mapping,timestamp:gp.timestamp,"
                + "hapticActuators:gp.hapticActuators,vibrationActuator:gp.vibrationActuator,"
                + "hand:gp.hand,pose:gp.pose};}"
                + "navigator.getGamepads=function(){"
                + "var list=orig();if(window.__lunaControllerMode===2)return list;"
                + "var out=[];for(var i=0;i<list.length;i++){out.push(wrapPad(list[i]));}"
                + "return out;};"
                + "})();";
    }

    private WebView webView;
    private String loadedProfileId;
    private CookieManager activeCookieManager;
    private FrameLayout rootLayout;
    private FrameLayout webViewContainer;
    private LinearLayout loadingOverlay;
    private TextView loadingText;
    private LinearLayout errorOverlay;
    private LinearLayout profilePickerOverlay;
    private TextView profilePickerTitle;
    private TextView profilePickerHint;
    private LinearLayout profileCardsContainer;
    private TextView manageProfilesButton;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private SharedPreferences prefs;
    private ProfileManager profileManager;
    private UpdateChecker updateChecker;
    private AlertDialog activeDialog;
    private PhoneKeyboardServer phoneKeyboardServer;
    private boolean multiProfileSupported;
    private boolean manageMode;
    // Set when the display mode changes: the old history was rendered under a
    // different UA, so drop it once the reloaded page finishes.
    private boolean clearHistoryOnLoad;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        profileManager = new ProfileManager(this);
        multiProfileSupported = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE);

        rootLayout = findViewById(R.id.root);
        webViewContainer = findViewById(R.id.webview_container);
        loadingOverlay = findViewById(R.id.loading_overlay);
        loadingText = findViewById(R.id.loading_text);
        errorOverlay = findViewById(R.id.error_overlay);
        profilePickerOverlay = findViewById(R.id.profile_picker_overlay);
        profilePickerTitle = findViewById(R.id.profile_picker_title);
        profilePickerHint = findViewById(R.id.profile_picker_hint);
        profileCardsContainer = findViewById(R.id.profile_cards_container);
        manageProfilesButton = findViewById(R.id.manage_profiles_button);

        manageProfilesButton.setOnClickListener(v -> {
            manageMode = !manageMode;
            renderProfileCards();
        });

        findViewById(R.id.retry_button).setOnClickListener(v -> {
            errorOverlay.setVisibility(View.GONE);
            if (webView != null) {
                showLoading("Loading " + profileManager.getActiveProfile().label + "…");
                webView.setVisibility(View.VISIBLE);
                webView.reload();
            } else {
                loadProfile(profileManager.getActiveProfile());
            }
        });

        setupImmersiveMode();

        updateChecker = new UpdateChecker(this, prefs);
        updateChecker.checkDaily();

        if (!multiProfileSupported && !profileManager.hasShownOutdatedNotice()) {
            showWebViewOutdatedNotice();
        }

        if (multiProfileSupported && profileManager.shouldShowPickerOnLaunch()) {
            showProfilePicker();
        } else {
            loadProfile(profileManager.getActiveProfile());
        }
    }

    // ── Loading State ──────────────────────────────────────────────────

    private void showLoading(String message) {
        if (loadingText != null) {
            loadingText.setText(message);
        }
        if (loadingOverlay != null) {
            loadingOverlay.setVisibility(View.VISIBLE);
        }
    }

    private void hideLoading() {
        if (loadingOverlay != null) {
            loadingOverlay.setVisibility(View.GONE);
        }
    }

    // ── Profile & WebView Lifecycle ────────────────────────────────────

    private void loadProfile(ProfileManager.ProfileEntry profile) {
        hideProfilePicker();
        errorOverlay.setVisibility(View.GONE);
        hideCustomView();
        showLoading("Loading " + profile.label + "…");

        String targetId = multiProfileSupported ? profile.id : Profile.DEFAULT_PROFILE_NAME;
        profileManager.setActiveProfile(targetId);

        // Reuse is intentionally avoided when switching profiles to prevent
        // session/cookie bleed across Amazon accounts.
        destroyCurrentWebView();

        WebView newWebView = new WebView(this);
        newWebView.setBackgroundColor(Color.BLACK);
        newWebView.setFocusable(true);
        newWebView.setFocusableInTouchMode(true);
        newWebView.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        CookieManager cookieManager = null;
        if (multiProfileSupported) {
            ProfileStore store = ProfileStore.getInstance();
            Profile webProfile = store.getOrCreateProfile(targetId);
            WebViewCompat.setProfile(newWebView, targetId);
            cookieManager = webProfile.getCookieManager();
        } else {
            cookieManager = CookieManager.getInstance();
        }

        webView = newWebView;
        loadedProfileId = targetId;
        activeCookieManager = cookieManager;

        setupWebView(webView);
        setupCookies(webView, activeCookieManager);

        webViewContainer.addView(webView);
        webView.requestFocus();
        webView.loadUrl(LUNA_URL);
    }

    private void destroyCurrentWebView() {
        if (webView == null) return;
        WebView old = webView;
        CookieManager oldCookies = activeCookieManager;
        webView = null;
        loadedProfileId = null;
        activeCookieManager = null;

        try {
            old.stopLoading();
            old.onPause();
            if (oldCookies != null) {
                oldCookies.flush();
            }
            ViewGroup parent = (ViewGroup) old.getParent();
            if (parent != null) {
                parent.removeView(old);
            }
            old.destroy();
        } catch (Exception ignored) {
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void setupWebView(WebView view) {
        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setOffscreenPreRaster(true);
        // Handle window.open() / target="_blank" (e.g., Amazon 2FA or OAuth flows)
        // by routing them back into this same isolated WebView via onCreateWindow.
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(true);

        applyDisplayMode(view);

        // Remove X-Requested-With header (WebView detection vector)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            WebSettingsCompat.setRequestedWithHeaderOriginAllowList(
                    settings, Collections.emptySet());
        }

        // Disable safe browsing URL checks (adds latency to every navigation)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)) {
            WebSettingsCompat.setSafeBrowsingEnabled(settings, false);
        }

        // Install gamepad face-button remap before page JS runs (all frames).
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(
                    view,
                    buildGamepadRemapJs(getControllerMode()),
                    Collections.singleton("*"));
        }

        view.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        view.setWebViewClient(new LunaWebViewClient());
        view.setWebChromeClient(new LunaWebChromeClient());
    }

    private int getUaMode() {
        int mode = prefs.getInt(PREF_UA_MODE, 0);
        return (mode >= 0 && mode < UA_STRINGS.length) ? mode : 0;
    }

    private int getZoomMode() {
        int mode = prefs.getInt(PREF_ZOOM_MODE, 0);
        return (mode >= 0 && mode < ZOOM_SCALES.length) ? mode : 0;
    }

    private int getControllerMode() {
        int mode = prefs.getInt(PREF_CONTROLLER_MODE, CONTROLLER_MODE_AUTO);
        return (mode >= 0 && mode < CONTROLLER_MODE_NAMES.length) ? mode : CONTROLLER_MODE_AUTO;
    }

    // Apply the saved user-agent and matching viewport/zoom. Desktop/TV modes
    // enable wide viewport + overview mode and inject a 1920px viewport meta
    // tag so high-density TV boxes (e.g., Shield reporting 960dp @ 2x) don't
    // render overscaled. Explicit zoom presets let the user fine-tune scale.
    private void applyDisplayMode(WebView view) {
        if (view == null) return;
        int mode = getUaMode();
        int zoomMode = getZoomMode();
        WebSettings settings = view.getSettings();
        settings.setUserAgentString(UA_STRINGS[mode]);
        settings.setUseWideViewPort(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);

        if (zoomMode > 0) {
            settings.setLoadWithOverviewMode(false);
            view.setInitialScale(ZOOM_SCALES[zoomMode]);
        } else {
            settings.setLoadWithOverviewMode(true);
            view.setInitialScale(0);
        }
    }

    private void setupCookies(WebView view, CookieManager cm) {
        if (cm == null) return;
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(view, true);
    }

    // ── Profile Picker UI ──────────────────────────────────────────────

    private boolean isProfilePickerVisible() {
        return profilePickerOverlay.getVisibility() == View.VISIBLE;
    }

    private void showProfilePicker() {
        if (!multiProfileSupported) {
            showWebViewOutdatedDialog();
            return;
        }
        manageMode = false;
        hideLoading();
        renderProfileCards();
        profilePickerOverlay.setVisibility(View.VISIBLE);
    }

    private void hideProfilePicker() {
        manageMode = false;
        profilePickerOverlay.setVisibility(View.GONE);
    }

    private void renderProfileCards() {
        profilePickerTitle.setText(manageMode
                ? R.string.profile_picker_manage_title
                : R.string.profile_picker_title);
        profilePickerHint.setText(manageMode
                ? R.string.profile_picker_manage_hint
                : R.string.profile_picker_hint);
        manageProfilesButton.setText(manageMode
                ? R.string.profile_done
                : R.string.profile_manage);

        profileCardsContainer.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(this);
        List<ProfileManager.ProfileEntry> profiles = profileManager.getProfiles();
        String activeId = profileManager.getActiveProfile().id;
        View viewToFocus = null;

        for (ProfileManager.ProfileEntry entry : profiles) {
            View card = inflater.inflate(R.layout.item_profile_card, profileCardsContainer, false);
            TextView avatar = card.findViewById(R.id.profile_avatar);
            TextView label = card.findViewById(R.id.profile_label);
            TextView badge = card.findViewById(R.id.profile_active_badge);

            avatar.setText(entry.initial());
            avatar.setBackgroundTintList(ColorStateList.valueOf(parseColorSafe(entry.avatarColor)));
            label.setText(entry.label);

            boolean isActive = entry.id.equals(activeId);
            card.setSelected(isActive && !manageMode);

            if (manageMode) {
                badge.setText(R.string.profile_edit_badge);
                badge.setVisibility(View.VISIBLE);
            } else {
                badge.setText(R.string.profile_active);
                badge.setVisibility(isActive ? View.VISIBLE : View.INVISIBLE);
            }

            card.setOnFocusChangeListener((v, hasFocus) -> animateCardFocus(v, hasFocus));
            card.setOnClickListener(v -> {
                if (manageMode) {
                    showProfileOptionsDialog(entry);
                } else if (entry.id.equals(loadedProfileId) && webView != null) {
                    hideProfilePicker();
                    refocusWebView();
                } else {
                    loadProfile(entry);
                }
            });
            card.setOnLongClickListener(v -> {
                showProfileOptionsDialog(entry);
                return true;
            });
            card.setOnKeyListener((v, keyCode, event) -> {
                if (event.getAction() == KeyEvent.ACTION_DOWN
                        && keyCode == KeyEvent.KEYCODE_MENU) {
                    showProfileOptionsDialog(entry);
                    return true;
                }
                return false;
            });

            profileCardsContainer.addView(card);
            if (isActive || viewToFocus == null) {
                viewToFocus = card;
            }
        }

        // Trailing "+ Add Profile" card (hidden in Manage mode to keep focus crisp)
        if (!manageMode) {
            View addCard = inflater.inflate(R.layout.item_profile_card, profileCardsContainer, false);
            TextView addAvatar = addCard.findViewById(R.id.profile_avatar);
            TextView addLabel = addCard.findViewById(R.id.profile_label);
            TextView addBadge = addCard.findViewById(R.id.profile_active_badge);

            addAvatar.setText("+");
            addAvatar.setBackgroundTintList(ColorStateList.valueOf(Color.parseColor("#2E2E4A")));
            addLabel.setText(R.string.profile_add);
            addBadge.setVisibility(View.INVISIBLE);

            addCard.setOnFocusChangeListener((v, hasFocus) -> animateCardFocus(v, hasFocus));
            addCard.setOnClickListener(v -> showAddProfileDialog());
            profileCardsContainer.addView(addCard);

            if (viewToFocus == null) {
                viewToFocus = addCard;
            }
        }

        final View focusTarget = viewToFocus != null ? viewToFocus : manageProfilesButton;
        focusTarget.post(focusTarget::requestFocus);
    }

    private void animateCardFocus(View view, boolean hasFocus) {
        float scale = hasFocus ? 1.08f : 1.0f;
        view.animate()
                .scaleX(scale)
                .scaleY(scale)
                .setDuration(120)
                .start();
    }

    private int parseColorSafe(String hex) {
        try {
            return Color.parseColor(hex);
        } catch (Exception ignored) {
            return Color.parseColor("#6C3FC5");
        }
    }

    // ── Profile Dialogs & Color Picker ─────────────────────────────────

    private void showAddProfileDialog() {
        if (isFinishing() || isDestroyed()) return;
        float density = getResources().getDisplayMetrics().density;
        int pad = Math.round(20 * density);

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, pad / 2);

        EditText input = createProfileNameInput("");
        container.addView(input);

        TextView colorLabel = new TextView(this);
        colorLabel.setText("Avatar color");
        colorLabel.setTextColor(Color.parseColor("#B0B0C8"));
        colorLabel.setTextSize(13);
        colorLabel.setPadding(0, Math.round(16 * density), 0, Math.round(8 * density));
        container.addView(colorLabel);

        String[] selectedColor = {profileManager.suggestNextColor()};
        LinearLayout swatchRow = buildColorSwatchRow(selectedColor[0], chosen -> selectedColor[0] = chosen);
        container.addView(swatchRow);

        activeDialog = new AlertDialog.Builder(this)
                .setTitle("Add Amazon account")
                .setMessage("Enter a name for this Amazon account profile:")
                .setView(container)
                .setPositiveButton("Create", (dialog, which) -> {
                    ProfileManager.ProfileEntry created =
                            profileManager.createProfile(input.getText().toString(), selectedColor[0]);
                    loadProfile(created);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showProfileOptionsDialog(ProfileManager.ProfileEntry entry) {
        if (isFinishing() || isDestroyed()) return;
        String[] options = entry.isDefault()
                ? new String[]{"Rename", "Change color"}
                : new String[]{"Rename", "Change color", "Delete"};
        activeDialog = new AlertDialog.Builder(this)
                .setTitle(entry.label)
                .setItems(options, (dialog, which) -> {
                    if (which == 0) {
                        showRenameProfileDialog(entry);
                    } else if (which == 1) {
                        showColorPickerDialog(entry);
                    } else {
                        showDeleteProfileDialog(entry);
                    }
                })
                .show();
    }

    private void showRenameProfileDialog(ProfileManager.ProfileEntry entry) {
        if (isFinishing() || isDestroyed()) return;
        EditText input = createProfileNameInput(entry.label);
        activeDialog = new AlertDialog.Builder(this)
                .setTitle("Rename profile")
                .setView(input)
                .setPositiveButton("Save", (dialog, which) -> {
                    if (profileManager.renameProfile(entry.id, input.getText().toString())) {
                        renderProfileCards();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showColorPickerDialog(ProfileManager.ProfileEntry entry) {
        if (isFinishing() || isDestroyed()) return;
        float density = getResources().getDisplayMetrics().density;
        int pad = Math.round(20 * density);

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setGravity(Gravity.CENTER_HORIZONTAL);
        container.setPadding(pad, pad, pad, pad);

        String[] selectedColor = {entry.avatarColor};
        LinearLayout swatchRow = buildColorSwatchRow(selectedColor[0], chosen -> selectedColor[0] = chosen);
        container.addView(swatchRow);

        activeDialog = new AlertDialog.Builder(this)
                .setTitle("Avatar color for " + entry.label)
                .setView(container)
                .setPositiveButton("Save", (dialog, which) -> {
                    if (profileManager.updateProfileColor(entry.id, selectedColor[0])) {
                        renderProfileCards();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private interface ColorSelectedListener {
        void onColorSelected(String hex);
    }

    private LinearLayout buildColorSwatchRow(String initialColor, ColorSelectedListener listener) {
        float density = getResources().getDisplayMetrics().density;
        int size = Math.round(36 * density);
        int margin = Math.round(6 * density);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        String[] palette = ProfileManager.AVATAR_PALETTE;
        View[] swatches = new View[palette.length];
        String[] current = {initialColor};

        Runnable refreshBorders = () -> {
            for (int i = 0; i < palette.length; i++) {
                View s = swatches[i];
                boolean isSelected = palette[i].equalsIgnoreCase(current[0]);
                boolean isFocused = s.hasFocus();
                GradientDrawable bg = new GradientDrawable();
                bg.setShape(GradientDrawable.OVAL);
                bg.setColor(parseColorSafe(palette[i]));
                if (isFocused) {
                    bg.setStroke(Math.round(3 * density), Color.WHITE);
                } else if (isSelected) {
                    bg.setStroke(Math.round(2 * density), Color.parseColor("#E0E0FF"));
                }
                s.setBackground(bg);
                float scale = isFocused ? 1.18f : (isSelected ? 1.08f : 1.0f);
                s.setScaleX(scale);
                s.setScaleY(scale);
            }
        };

        for (int i = 0; i < palette.length; i++) {
            final String hex = palette[i];
            View swatch = new View(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
            lp.setMargins(margin, margin, margin, margin);
            swatch.setLayoutParams(lp);
            swatch.setFocusable(true);
            swatch.setClickable(true);
            swatch.setContentDescription("Color " + hex);

            swatch.setOnFocusChangeListener((v, hasFocus) -> refreshBorders.run());
            swatch.setOnClickListener(v -> {
                current[0] = hex;
                listener.onColorSelected(hex);
                refreshBorders.run();
            });

            swatches[i] = swatch;
            row.addView(swatch);
        }

        refreshBorders.run();
        return row;
    }

    private void showDeleteProfileDialog(ProfileManager.ProfileEntry entry) {
        if (isFinishing() || isDestroyed() || entry.isDefault()) return;
        activeDialog = new AlertDialog.Builder(this)
                .setTitle("Delete \"" + entry.label + "\"?")
                .setMessage("This will sign out and clear all cookies and saved data for this profile.")
                .setPositiveButton("Delete", (dialog, which) -> deleteProfile(entry))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void deleteProfile(ProfileManager.ProfileEntry entry) {
        if (entry.isDefault()) return;

        // ProfileStore.deleteProfile requires no live WebView bound to that profile.
        boolean deletedLoadedProfile = entry.id.equals(loadedProfileId);
        if (deletedLoadedProfile) {
            destroyCurrentWebView();
        }

        if (multiProfileSupported) {
            try {
                ProfileStore.getInstance().deleteProfile(entry.id);
            } catch (Exception e) {
                Toast.makeText(this, "Could not clear WebView data: " + e.getMessage(),
                        Toast.LENGTH_LONG).show();
            }
        }

        profileManager.deleteProfile(entry.id);
        renderProfileCards();
    }

    private EditText createProfileNameInput(String prefill) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        input.setSingleLine(true);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setHint("e.g., Chris, Lauren");
        input.setText(prefill);
        if (prefill != null && !prefill.isEmpty()) {
            input.setSelection(prefill.length());
        }
        int pad = Math.round(16 * getResources().getDisplayMetrics().density);
        input.setPadding(pad, pad / 2, pad, pad / 2);
        return input;
    }

    private void showWebViewOutdatedNotice() {
        profileManager.markOutdatedNoticeShown();
        showWebViewOutdatedDialog();
    }

    private void showWebViewOutdatedDialog() {
        if (isFinishing() || isDestroyed()) return;
        activeDialog = new AlertDialog.Builder(this)
                .setTitle("Update Android System WebView")
                .setMessage("Your device's Android System WebView does not support multiple "
                        + "profiles yet. Update \"Android System WebView\" from the Google Play "
                        + "Store to enable household account switching.\n\n"
                        + "Continuing with the default profile for now.")
                .setPositiveButton("OK", null)
                .setOnDismissListener(dialog -> refocusWebView())
                .show();
    }

    // ── Settings ───────────────────────────────────────────────────────

    private void showSettingsDialog() {
        if (isFinishing() || isDestroyed()) return;
        ProfileManager.ProfileEntry active = profileManager.getActiveProfile();
        String askLabel = profileManager.isAskProfileOnLaunch() ? "On" : "Off";
        String[] items = {
                "Switch profile (" + active.label + ")",
                "Type from phone (QR)",
                "Ask for profile on launch: " + askLabel,
                "Display mode: " + UA_MODE_NAMES[getUaMode()],
                "Zoom / scale: " + ZOOM_MODE_NAMES[getZoomMode()],
                "Controller buttons: " + CONTROLLER_MODE_NAMES[getControllerMode()],
                "Check for updates",
        };
        activeDialog = new AlertDialog.Builder(this)
                .setTitle("Luna TV " + BuildConfig.VERSION_NAME)
                .setItems(items, (dialog, which) -> {
                    if (which == 0) {
                        showProfilePicker();
                    } else if (which == 1) {
                        showPhoneKeyboardDialog();
                    } else if (which == 2) {
                        boolean next = !profileManager.isAskProfileOnLaunch();
                        profileManager.setAskProfileOnLaunch(next);
                        Toast.makeText(this,
                                "Ask for profile on launch: " + (next ? "On" : "Off"),
                                Toast.LENGTH_SHORT).show();
                        refocusWebView();
                    } else if (which == 3) {
                        showDisplayModeDialog();
                    } else if (which == 4) {
                        showZoomModeDialog();
                    } else if (which == 5) {
                        showControllerModeDialog();
                    } else {
                        updateChecker.checkNow();
                    }
                })
                .setOnDismissListener(dialog -> {
                    if (!isProfilePickerVisible()) {
                        refocusWebView();
                    }
                })
                .show();
    }

    private void showControllerModeDialog() {
        if (isFinishing() || isDestroyed()) return;
        int current = getControllerMode();
        activeDialog = new AlertDialog.Builder(this)
                .setTitle("Controller buttons")
                .setSingleChoiceItems(CONTROLLER_MODE_NAMES, current, (dialog, which) -> {
                    dialog.dismiss();
                    prefs.edit().putInt(PREF_CONTROLLER_MODE, which).apply();
                    if (webView != null) {
                        webView.evaluateJavascript(buildGamepadRemapJs(which), null);
                    }
                    Toast.makeText(this,
                            "Controller buttons: " + CONTROLLER_MODE_NAMES[which],
                            Toast.LENGTH_SHORT).show();
                })
                .setOnDismissListener(dialog -> refocusWebView())
                .show();
    }

    // ── Phone Keyboard QR Companion ────────────────────────────────────

    private void stopPhoneKeyboardServer() {
        if (phoneKeyboardServer != null) {
            phoneKeyboardServer.stop();
            phoneKeyboardServer = null;
        }
    }

    private void showPhoneKeyboardDialog() {
        if (isFinishing() || isDestroyed()) return;
        stopPhoneKeyboardServer();

        PhoneKeyboardServer server = new PhoneKeyboardServer(new PhoneKeyboardServer.Callback() {
            @Override
            public void onText(String text, boolean submit) {
                runOnUiThread(() -> injectPhoneText(text, submit));
            }

            @Override
            public void onAction(String action) {
                runOnUiThread(() -> injectPhoneAction(action));
            }
        });

        String url;
        Bitmap qr;
        try {
            url = server.start();
            int qrSize = Math.round(220 * getResources().getDisplayMetrics().density);
            qr = PhoneKeyboardServer.generateQrBitmap(url, qrSize);
        } catch (Exception e) {
            server.stop();
            Toast.makeText(this, "Could not start phone keyboard: " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
            refocusWebView();
            return;
        }

        phoneKeyboardServer = server;

        float density = getResources().getDisplayMetrics().density;
        int pad = Math.round(20 * density);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setGravity(Gravity.CENTER_HORIZONTAL);
        container.setPadding(pad, pad, pad, pad / 2);

        TextView msg = new TextView(this);
        msg.setText("Scan with your phone to type or paste into the active TV input field:");
        msg.setTextColor(Color.parseColor("#D0D0E8"));
        msg.setTextSize(14);
        msg.setGravity(Gravity.CENTER);
        msg.setPadding(0, 0, 0, Math.round(14 * density));
        container.addView(msg);

        ImageView qrView = new ImageView(this);
        qrView.setImageBitmap(qr);
        qrView.setBackgroundColor(Color.WHITE);
        int qrPad = Math.round(10 * density);
        qrView.setPadding(qrPad, qrPad, qrPad, qrPad);
        container.addView(qrView);

        TextView urlView = new TextView(this);
        urlView.setText(url);
        urlView.setTextColor(Color.WHITE);
        urlView.setTextSize(15);
        urlView.setGravity(Gravity.CENTER);
        urlView.setPadding(0, Math.round(14 * density), 0, 0);
        container.addView(urlView);

        activeDialog = new AlertDialog.Builder(this)
                .setTitle("Type from phone")
                .setView(container)
                .setPositiveButton("Close", null)
                .setOnDismissListener(dialog -> {
                    stopPhoneKeyboardServer();
                    refocusWebView();
                })
                .show();
    }

    private void injectPhoneText(String text, boolean submit) {
        if (webView == null || isFinishing() || isDestroyed()) return;
        String quoted = JSONObject.quote(text);
        String js = "(function(){"
                + "var el=document.activeElement;"
                + "if(!el||!/^(INPUT|TEXTAREA)$/i.test(el.tagName)){"
                + "el=document.querySelector('input:not([type=hidden]):not([disabled]),textarea:not([disabled])');"
                + "if(el)el.focus();}"
                + "if(!el)return;"
                + "var proto=el.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;"
                + "var setter=Object.getOwnPropertyDescriptor(proto,'value');"
                + "if(setter&&setter.set){setter.set.call(el," + quoted + ");}else{el.value=" + quoted + ";}"
                + "el.dispatchEvent(new Event('input',{bubbles:true}));"
                + "el.dispatchEvent(new Event('change',{bubbles:true}));"
                + (submit
                ? "var opts={key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,cancelable:true};"
                + "el.dispatchEvent(new KeyboardEvent('keydown',opts));"
                + "el.dispatchEvent(new KeyboardEvent('keyup',opts));"
                + "if(el.form){if(el.form.requestSubmit){el.form.requestSubmit();}else{el.form.submit();}}"
                : "")
                + "})();";
        webView.evaluateJavascript(js, null);
    }

    private void injectPhoneAction(String action) {
        if (webView == null || isFinishing() || isDestroyed()) return;
        String js;
        if ("clear".equals(action)) {
            js = "(function(){var el=document.activeElement;"
                    + "if(!el||!/^(INPUT|TEXTAREA)$/i.test(el.tagName))return;"
                    + "var proto=el.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;"
                    + "var setter=Object.getOwnPropertyDescriptor(proto,'value');"
                    + "if(setter&&setter.set){setter.set.call(el,'');}else{el.value='';}"
                    + "el.dispatchEvent(new Event('input',{bubbles:true}));"
                    + "el.dispatchEvent(new Event('change',{bubbles:true}));})();";
        } else if ("backspace".equals(action)) {
            js = "(function(){var el=document.activeElement;"
                    + "if(!el||!/^(INPUT|TEXTAREA)$/i.test(el.tagName)||!el.value)return;"
                    + "var nv=el.value.slice(0,-1);"
                    + "var proto=el.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;"
                    + "var setter=Object.getOwnPropertyDescriptor(proto,'value');"
                    + "if(setter&&setter.set){setter.set.call(el,nv);}else{el.value=nv;}"
                    + "el.dispatchEvent(new Event('input',{bubbles:true}));"
                    + "el.dispatchEvent(new Event('change',{bubbles:true}));})();";
        } else if ("next".equals(action)) {
            js = "(function(){"
                    + "var list=Array.prototype.slice.call(document.querySelectorAll("
                    + "'input:not([type=hidden]):not([disabled]),textarea:not([disabled]),button:not([disabled])'));"
                    + "list=list.filter(function(x){return x.offsetParent!==null;});"
                    + "if(!list.length)return;"
                    + "var i=list.indexOf(document.activeElement);"
                    + "var next=list[(i+1)%list.length];"
                    + "next.focus();})();";
        } else {
            return;
        }
        webView.evaluateJavascript(js, null);
    }

    private void showZoomModeDialog() {
        if (isFinishing() || isDestroyed()) return;
        int current = getZoomMode();
        activeDialog = new AlertDialog.Builder(this)
                .setTitle("Zoom / scale")
                .setSingleChoiceItems(ZOOM_MODE_NAMES, current, (dialog, which) -> {
                    dialog.dismiss();
                    if (which != current) {
                        prefs.edit().putInt(PREF_ZOOM_MODE, which).apply();
                        if (webView != null) {
                            showLoading("Applying zoom…");
                            applyDisplayMode(webView);
                            webView.reload();
                        }
                    }
                })
                .setOnDismissListener(dialog -> refocusWebView())
                .show();
    }

    private void showDisplayModeDialog() {
        if (isFinishing() || isDestroyed()) return;
        int current = getUaMode();
        activeDialog = new AlertDialog.Builder(this)
                .setTitle("Display mode")
                .setSingleChoiceItems(UA_MODE_NAMES, current, (dialog, which) -> {
                    dialog.dismiss();
                    if (which != current) {
                        prefs.edit().putInt(PREF_UA_MODE, which).apply();
                        if (webView != null) {
                            showLoading("Switching display mode…");
                            applyDisplayMode(webView);
                            clearHistoryOnLoad = true;
                            webView.loadUrl(LUNA_URL);
                        }
                    }
                })
                .setOnDismissListener(dialog -> refocusWebView())
                .show();
    }

    private void refocusWebView() {
        if (!isFinishing() && !isDestroyed() && webView != null && !isProfilePickerVisible()) {
            webView.requestFocus();
        }
    }

    // ── Immersive Mode ─────────────────────────────────────────────────

    private void setupImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Window window = getWindow();
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.systemBars());
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            setupImmersiveMode();
        }
    }

    // ── Keys: Back (Xbox B) and Menu ───────────────────────────────────
    //
    // Short Back press: exit manage mode → dismiss picker → exit fullscreen → go back → exit app.
    // Long Back press (outside fullscreen video / picker): settings dialog.
    // Menu key (TV remote): card options in picker, settings dialog otherwise.

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU && customView == null && !isProfilePickerVisible()) {
            showSettingsDialog();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            event.startTracking();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyLongPress(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && customView == null && !isProfilePickerVisible()) {
            showSettingsDialog();
            return true;
        }
        return super.onKeyLongPress(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK
                && event.isTracking() && !event.isCanceled()) {
            if (isProfilePickerVisible()) {
                if (manageMode) {
                    manageMode = false;
                    renderProfileCards();
                } else if (webView != null) {
                    hideProfilePicker();
                    refocusWebView();
                } else {
                    finish();
                }
                return true;
            }
            if (customView != null) {
                hideCustomView();
                return true;
            }
            if (webView != null && webView.canGoBack()) {
                webView.goBack();
                return true;
            }
            finish();
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    // ── HTML5 Fullscreen ───────────────────────────────────────────────

    private void hideCustomView() {
        if (customView == null) return;
        rootLayout.removeView(customView);
        customView = null;
        if (webView != null) {
            webView.setVisibility(View.VISIBLE);
        }
        if (customViewCallback != null) {
            customViewCallback.onCustomViewHidden();
            customViewCallback = null;
        }
        setupImmersiveMode();
    }

    // ── Lifecycle ──────────────────────────────────────────────────────

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
        }
        setupImmersiveMode();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (webView != null) {
            webView.onPause();
        }
        if (activeCookieManager != null) {
            activeCookieManager.flush();
        }
    }

    @Override
    protected void onDestroy() {
        stopPhoneKeyboardServer();
        if (activeDialog != null && activeDialog.isShowing()) {
            activeDialog.dismiss();
        }
        destroyCurrentWebView();
        super.onDestroy();
    }

    // ── WebViewClient ──────────────────────────────────────────────────

    private class LunaWebViewClient extends WebViewClient {

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return false;
        }

        @Override
        public void onPageCommitVisible(WebView view, String url) {
            if (view != webView) return;
            hideLoading();
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (view != webView) return;
            if (clearHistoryOnLoad) {
                clearHistoryOnLoad = false;
                view.clearHistory();
            }
            hideLoading();
            errorOverlay.setVisibility(View.GONE);
            view.setVisibility(View.VISIBLE);
            view.evaluateJavascript(FULLSCREEN_SPOOF_JS, null);
            view.evaluateJavascript(buildGamepadRemapJs(getControllerMode()), null);
            if (getUaMode() != MODE_MOBILE) {
                view.evaluateJavascript(VIEWPORT_1920_JS, null);
            }
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request,
                                    WebResourceError error) {
            if (view != webView) return;
            if (request.isForMainFrame()) {
                hideLoading();
                view.setVisibility(View.GONE);
                errorOverlay.setVisibility(View.VISIBLE);
            }
        }

        @Override
        public void onReceivedSslError(WebView view, SslErrorHandler handler,
                                       android.net.http.SslError error) {
            handler.cancel();
        }
    }

    // ── WebChromeClient ────────────────────────────────────────────────

    private class LunaWebChromeClient extends WebChromeClient {

        @Override
        public void onPermissionRequest(PermissionRequest request) {
            runOnUiThread(() -> request.grant(request.getResources()));
        }

        @Override
        public boolean onCreateWindow(WebView view, boolean isDialog,
                                      boolean isUserGesture, Message resultMsg) {
            // Route target="_blank" and JS window.open() popups (e.g., Amazon
            // 2FA or OAuth linking) into the current isolated profile WebView.
            WebView tempView = new WebView(MainActivity.this);
            if (multiProfileSupported && loadedProfileId != null) {
                WebViewCompat.setProfile(tempView, loadedProfileId);
            }
            final boolean[] handled = {false};
            tempView.setWebViewClient(new WebViewClient() {
                private void forwardAndDestroy(String url) {
                    if (handled[0] || url == null || url.isEmpty() || "about:blank".equals(url)) {
                        return;
                    }
                    handled[0] = true;
                    if (webView != null) {
                        webView.loadUrl(url);
                    }
                    tempView.post(() -> {
                        try {
                            tempView.stopLoading();
                            tempView.destroy();
                        } catch (Exception ignored) {
                        }
                    });
                }

                @Override
                public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                    forwardAndDestroy(req.getUrl().toString());
                    return true;
                }

                @Override
                public void onPageStarted(WebView v, String url, Bitmap favicon) {
                    forwardAndDestroy(url);
                }
            });

            WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
            transport.setWebView(tempView);
            resultMsg.sendToTarget();
            return true;
        }

        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            if (customView != null) {
                callback.onCustomViewHidden();
                return;
            }
            customView = view;
            customViewCallback = callback;
            if (webView != null) {
                webView.setVisibility(View.GONE);
            }
            rootLayout.addView(customView, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            setupImmersiveMode();
        }

        @Override
        public void onHideCustomView() {
            hideCustomView();
        }
    }
}
