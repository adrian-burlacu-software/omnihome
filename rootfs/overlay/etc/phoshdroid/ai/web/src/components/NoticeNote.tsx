import React from 'react';

interface NoticeNoteProps {
  text: string;
}

export const NoticeNote: React.FC<NoticeNoteProps> = ({ text }) => {
  if (!text.trim()) return null;
  return (
    <div className="notice-note" role="note">
      <span className="notice-note__glyph" aria-hidden="true">
        ·
      </span>
      <span>{text}</span>
    </div>
  );
};
