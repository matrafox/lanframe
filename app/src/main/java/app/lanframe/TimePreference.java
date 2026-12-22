package app.lanframe;

import android.content.Context;
import android.content.res.TypedArray;
import android.preference.DialogPreference;
import android.util.AttributeSet;
import android.view.View;
import android.widget.TimePicker;

import java.util.Locale;

/** Time preference (HH:mm) with a time picker instead of typing. */
@SuppressWarnings("deprecation")
public class TimePreference extends DialogPreference {
    private String value = "00:00";
    private TimePicker picker;

    public TimePreference(Context context, AttributeSet attrs) {
        super(context, attrs);
        setPositiveButtonText("OK");
        setNegativeButtonText(Lang.s(R.string.cancel));
    }

    @Override
    protected View onCreateDialogView() {
        picker = new TimePicker(getContext());
        picker.setIs24HourView(true);
        return picker;
    }

    @Override
    protected void onBindDialogView(View v) {
        super.onBindDialogView(v);
        int m = Config.parseTime(value, 0);
        picker.setCurrentHour(m / 60);
        picker.setCurrentMinute(m % 60);
    }

    @Override
    protected void onDialogClosed(boolean positive) {
        super.onDialogClosed(positive);
        if (positive && picker != null) {
            picker.clearFocus();
            String v = String.format(Locale.US, "%02d:%02d", picker.getCurrentHour(), picker.getCurrentMinute());
            if (callChangeListener(v)) {
                value = v;
                persistString(v);
                notifyChanged();
            }
        }
    }

    @Override
    protected Object onGetDefaultValue(TypedArray a, int index) {
        return a.getString(index);
    }

    @Override
    protected void onSetInitialValue(boolean restore, Object def) {
        if (restore) {
            value = getPersistedString(value);
        } else {
            value = def != null ? (String) def : value;
            persistString(value);
        }
    }

    public String getTime() {
        return value;
    }
}
