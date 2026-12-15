package com.example.vault;

import javafx.scene.Group;
import javafx.scene.shape.SVGPath;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;

// Монохромные stroke-иконки 24×24 по путям Lucide (ISC License).
public final class Icons {

    public static final String LOCK =
            "M5 11h14a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2z "
            + "M7 11V7a5 5 0 0 1 10 0v4";

    public static final String SEARCH =
            "M3 11a8 8 0 1 0 16 0 8 8 0 1 0-16 0 "
            + "M21 21l-4.35-4.35";

    public static final String PLUS =
            "M5 12h14 M12 5v14";

    public static final String COPY =
            "M10 8h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H10a2 2 0 0 1-2-2V10a2 2 0 0 1 2-2z "
            + "M4 16a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2";

    public static final String EYE =
            "M2.062 12.348a1 1 0 0 1 0-.696 10.75 10.75 0 0 1 19.876 0 1 1 0 0 1 0 .696 10.75 10.75 0 0 1-19.876 0 "
            + "M12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6z";

    public static final String EYE_OFF =
            "M10.733 5.076a10.744 10.744 0 0 1 11.205 6.575 1 1 0 0 1 0 .696 10.747 10.747 0 0 1-1.444 2.49 "
            + "M14.084 14.158a3 3 0 0 1-4.242-4.242 "
            + "M17.479 17.499a10.75 10.75 0 0 1-15.417-5.151 1 1 0 0 1 0-.696 10.75 10.75 0 0 1 4.446-5.143 "
            + "M2 2l20 20";

    public static final String REFRESH =
            "M3 12a9 9 0 0 1 9-9 9.75 9.75 0 0 1 6.74 2.74L21 8 "
            + "M21 3v5h-5 "
            + "M21 12a9 9 0 0 1-9 9 9.75 9.75 0 0 1-6.74-2.74L3 16 "
            + "M8 16H3v5";

    public static final String TRASH =
            "M3 6h18 "
            + "M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6 "
            + "M8 6V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2 "
            + "M10 11v6 M14 11v6";

    public static final String SAVE =
            "M19 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h11l5 5v11a2 2 0 0 1-2 2z "
            + "M17 21v-8H7v8 "
            + "M7 3v5h8";

    public static final String SUN =
            "M12 2v2 M12 20v2 M4.93 4.93l1.41 1.41 M17.66 17.66l1.41 1.41 "
            + "M2 12h2 M20 12h2 M6.34 17.66l-1.41 1.41 M19.07 4.93l-1.41 1.41 "
            + "M12 8a4 4 0 1 1 0 8 4 4 0 0 1 0-8z";

    public static final String MOON =
            "M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z";

    public static final String KEY =
            "M15.5 7.5l2.3 2.3a1 1 0 0 0 1.4 0l2.1-2.1a1 1 0 0 0 0-1.4L19 4 "
            + "M21 2l-9.6 9.6 "
            + "M13 15.5a5.5 5.5 0 1 1-11 0 5.5 5.5 0 1 1 11 0";

    // 1. Приватный конструктор: класс только со статическими методами.
    private Icons() {
    }

    // 2. Создаёт SVG-иконку нужного размера.
    public static Group icon(String pathData, double size) {
        SVGPath path = new SVGPath();
        path.setContent(pathData);
        path.getStyleClass().add("icon");
        path.setStrokeLineCap(StrokeLineCap.ROUND);
        path.setStrokeLineJoin(StrokeLineJoin.ROUND);

        double scale = size / 24.0;
        path.setScaleX(scale);
        path.setScaleY(scale);
        return new Group(path);
    }
}

//Функция	Что делает
//1. Icons()	Приватный конструктор: класс только со статическими методами.
//2. icon(pathData, size)	Создаёт SVG-иконку и масштабирует её от сетки 24×24.
