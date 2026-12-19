// Пути в выходных артефактах — только относительные (задача 199b):
// абсолютные пути привязывают карты и золотые снимки к машине сборки,
// ломают тесты в другом чекауте и проверку личных данных (check-privacy).

import path from 'node:path';

// Путь от корня к файлу; разделитель '/' как в спецификации source map,
// независимо от платформы.
export function relativePath(root: string, file: string): string {
  return path.relative(root, file).split(path.sep).join('/');
}

// Абсолютный путь: начинается с '/' или с буквы диска Windows (C:\, C:/).
export function isAbsolutePath(candidate: string): boolean {
  return candidate.startsWith('/') || /^[A-Za-z]:[\\/]/.test(candidate);
}
