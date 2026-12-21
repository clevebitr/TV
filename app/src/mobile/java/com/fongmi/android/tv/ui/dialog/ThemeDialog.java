package com.fongmi.android.tv.ui.dialog;

import androidx.fragment.app.Fragment;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.R;
import com.fongmi.android.tv.databinding.DialogThemeBinding;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.ui.adapter.ThemeAdapter;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public class ThemeDialog extends BaseAlertDialog implements ThemeAdapter.OnClickListener {

    /** -1 = 关，0 = 跟随壁纸或背景色取色。 */
    private static final int[] THEME_COLORS = {-1, 0, 0xFF6750A4, 0xFF3949AB, 0xFF1E88E5, 0xFF00ACC1, 0xFF00897B, 0xFF43A047, 0xFF7CB342, 0xFFFB8C00, 0xFFE53935, 0xFFD81B60, 0xFF8E24AA, 0xFF6D4C41,};
    /** 背景色以中性色为主：灰阶，加几个低饱和色。 */
    private static final int[] BACKGROUND_COLORS = {0xFF121212, 0xFF1E1E1E, 0xFF2B2B2B, 0xFF404040, 0xFF5C5C5C, 0xFF808080, 0xFFBDBDBD, 0xFFF2F2F2, 0xFF37474F, 0xFF455A64, 0xFF4E5D52, 0xFF5D4037};

    private final int[] colors;
    private final int title;
    private final int selected;
    private final boolean background;
    private DialogThemeBinding binding;

    private ThemeDialog(int[] colors, int title, int selected, boolean background) {
        this.colors = colors;
        this.title = title;
        this.selected = selected;
        this.background = background;
    }

    public static void showTheme(Fragment fragment) {
        new ThemeDialog(THEME_COLORS, R.string.setting_theme_color, Setting.getThemeColor(), false).show(fragment.getChildFragmentManager(), null);
    }

    public static void showBackground(Fragment fragment) {
        new ThemeDialog(BACKGROUND_COLORS, R.string.setting_background_color, Setting.getBackgroundColor(), true).show(fragment.getChildFragmentManager(), null);
    }

    @Override
    protected ViewBinding getBinding() {
        return binding = DialogThemeBinding.inflate(getLayoutInflater());
    }

    @Override
    protected MaterialAlertDialogBuilder getBuilder() {
        return builder().setTitle(title).setView(getBinding().getRoot());
    }

    @Override
    protected void initView() {
        binding.recycler.setAdapter(new ThemeAdapter(this, colors, selected));
    }

    @Override
    public void onItemClick(int color) {
        Listener listener = (Listener) requireParentFragment();
        if (background) listener.setBackground(color);
        else listener.setTheme(color);
        dismiss();
    }

    public interface Listener {

        void setTheme(int color);

        void setBackground(int color);
    }
}
